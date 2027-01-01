package ch.endte.syncmatica.material.client;

import ch.endte.syncmatica.Syncmatica;
import ch.endte.syncmatica.data.ServerPlacement;
import ch.endte.syncmatica.litematica.LitematicManager;
import ch.endte.syncmatica.material.MaterialPackets.*;
import ch.endte.syncmatica.material.DemandIndex;
import java.io.ByteArrayOutputStream;
import ch.endte.syncmatica.material.Supplies;
import ch.endte.syncmatica.material.Supplies.Key;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.tooltip.Tooltip;
import net.minecraft.client.gui.screen.*;
import net.minecraft.client.gui.widget.*;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.enchantment.Enchantment;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;
import net.minecraft.text.Text;
import net.minecraft.util.math.BlockPos;
import java.util.*;

public final class MaterialScreen extends Screen {
    private static final int HEIGHT = 23;
    private static final String[] STATES = {"全部进度","已备齐","未备齐","已放置","未放完"};
    private static final String[] SORTS = {"缺口↓","需求↓","放置↓","库存↓","名称↑"};
    private static final String[] HEADERS = {"需求","已放","背包","容器","还缺"};
    private int top() { return placement!=null && mode!=3 ? 92 : 68; }
    private int category, state, sort;
    private boolean follow = true;
    private BuildProgress progress;
    private String progressIssue = "";
    private int liveCount, cachedCount;
    private String footer = "";
    private static final String[] MODES = {"投影需求", "只看缺料", "全部库存", "管理容器"};
    private final Screen parent;
    private final ServerPlacement placement;
    private final List<ServerPlacement> choices = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private final Map<Key,Long> incoming = new HashMap<>();
    private Map<Key,Long> stock = Map.of();
    private List<Marker> marks = List.of();
    private Requirements requirements;
    private record View(UUID hash, Set<String> enabled) {}
    private static final Map<View,Requirements> views = new LinkedHashMap<>(16,0.75f,true);
    private View view;
    private boolean waiting, fromServer;
    private int partIndex;
    private final ByteArrayOutputStream buffer = new ByteArrayOutputStream();
    static void resetCache() { views.clear(); }
    private String error = "", query = "";
    private int mode, offset, ticks;
    private boolean synced, partial, watching;
    private List<Marker> observedMarkers;
    private final ch.endte.syncmatica.material.InventoryMirror inventory = new ch.endte.syncmatica.material.InventoryMirror();
    private Supplies bag = new Supplies();
    private TextFieldWidget search;
    private record Row(Key key, String label, String detail, long need, long placed, long bag, long box) {
        long missing() { return Math.max(0, need-placed-bag-box); }
    }

    public static void open(ServerPlacement placement) {
        MinecraftClient mc = MinecraftClient.getInstance();
        mc.setScreen(new MaterialScreen(mc.currentScreen, placement));
    }

    private MaterialScreen(Screen parent, ServerPlacement placement) {
        super(Text.literal("共享投影材料清单"));
        this.parent = parent;
        this.placement = placement;
        if (placement != null) {
            var local = LitematicManager.getInstance().schematicFromSyncmatic(placement);
            view = new View(placement.getHash(),local == null ? null : Set.copyOf(local.getEnabledRelativeSubRegionPlacements().keySet()));
            resetProgress();
            requirements = views.get(view);
            if (requirements != null) fromServer = true;
            else if (ClientPlayNetworking.canSend(DemandQuery.ID)) waiting = true;
            else useLocal();
        }
    }

    private void resetProgress() {
        progress = null;
        progressIssue = "";
        var mc = MinecraftClient.getInstance();
        var local = LitematicManager.getInstance().schematicFromSyncmatic(placement);
        if (local==null || !local.isEnabled()) progressIssue="加载投影后核对已放";
        else if (mc.world==null || !placement.getDimension().equals(mc.world.getRegistryKey().getValue().toString()))
            progressIssue="跨维度未核对";
        else try {
            progress=BuildProgress.open(placement,local,follow ? BuildProgress.Range.current() : null,mc);
        } catch (RuntimeException e) { progressFailed(e); }
    }

    private void progressFailed(RuntimeException e) {
        Syncmatica.LOGGER.warn("Could not compare rendered materials", e);
        progress = null;
        progressIssue="进度不可用，显示总量";
        BuildProgress.clear();
    }

    private boolean sliced() { return progress!=null && progress.range!=null; }
    private Requirements current() { return sliced() ? progress.needs : requirements; }

    private void useLocal() {
        waiting = false;
        try { requirements = new Requirements(placement); }
        catch (IllegalStateException e) { error = e.getMessage(); }
        catch (RuntimeException e) { fail(e); }
    }

    void receive(DemandPart msg) {
        if (!waiting || !view.hash.equals(msg.hash())) return;
        if (msg.index()==0) { partIndex=0; buffer.reset(); }
        if (msg.parts()<1 || msg.parts()>DemandPart.LIMIT/DemandPart.CHUNK ||
            msg.index()!=partIndex++ || msg.index()>=msg.parts() || msg.bytes().length==0) {
            useLocal();
            return;
        }
        buffer.writeBytes(msg.bytes());
        if (partIndex!=msg.parts()) return;
        try {
            requirements = new Requirements(placement, DemandIndex.decode(buffer.toByteArray()), client);
            waiting = false;
            fromServer = true;
            views.put(view,requirements);
            while (views.size()>32) views.remove(views.keySet().iterator().next());
            rebuild();
        } catch (Exception ex) {
            Syncmatica.LOGGER.warn("Could not decode server material index",ex);
            useLocal();
        }
    }

    private void fail(Exception e) {
        Syncmatica.LOGGER.warn("Could not read shared materials", e);
        error = "投影读取失败，详情见客户端日志";
        requirements = null;
        footer=status();
    }

    @Override public boolean shouldPause() { return false; }
    @Override public void removed() {
        if (watching && client.getNetworkHandler()!=null && ClientPlayNetworking.canSend(Watch.ID))
            ClientPlayNetworking.send(new Watch(placement.getId(),false));
        watching = false;
        super.removed();
    }

    @Override public void close() { client.setScreen(parent); }

    private ButtonWidget button(String label, int x, int y, int w, Runnable action) {
        return addDrawableChild(ButtonWidget.builder(Text.literal(label), b -> action.run()).dimensions(x,y,w,19).build());
    }

    @Override protected void init() {
        button("返回", width-54, 5, 46, this::close);
        search = addDrawableChild(new TextFieldWidget(textRenderer, 10, 30,
            placement == null ? width-20 : width-205, 17, Text.literal("搜索")));
        search.setPlaceholder(Text.literal(placement == null ? "搜索共享投影" : "搜索名称、附魔或 ID"));
        search.setText(query);
        search.setChangedListener(s -> { query = s; offset = 0; rebuild(); });
        if (placement != null) {
            button(mode == 3 ? "投影需求" : MODES[mode], width-189, 29, 61, () -> {
                if (mode == 3) search.setText("");
                mode = mode == 3 ? 0 : (mode+1)%3;
                offset = 0;
                clearAndInit();
            });
            button(mode == 3 ? "回清单" : "容器", width-125, 29, 45, () -> {
                mode = mode == 3 ? 0 : 3;
                offset = 0;
                search.setText("");
                clearAndInit();
            });
            button("选择容器", width-77, 29, 69, () -> MaterialClient.select(placement.getId()))
                .active = ClientPlayNetworking.canSend(Request.ID);
            if (mode!=3) {
                int step=(width-16)/4;
                var filters=MaterialFilter.values();
                button(filters[category].label,8,53,step-2,() -> {
                    category=(category+1)%filters.length;
                    resetRows();
                });
                button(STATES[state],8+step,53,step-2,() -> {
                    state=(state+1)%STATES.length;
                    resetRows();
                });
                button(SORTS[sort],8+step*2,53,step-2,() -> {
                    sort=(sort+1)%SORTS.length;
                    resetRows();
                });
                var scope=button(sliced() ? "渲染层" : "整个投影",8+step*3,53,step,() -> {
                    follow=!follow;
                    resetProgress();
                    resetRows();
                });
                scope.active=progress!=null && BuildProgress.Range.current()!=null;
                scope.setTooltip(Tooltip.of(Text.literal(!progressIssue.isEmpty() ? progressIssue :
                    scope.active ? "在整个投影与当前渲染层间切换" : "Litematica 正在渲染全部层")));
            }
            if (ClientPlayNetworking.canSend(Watch.ID)) {
                if (!watching) ClientPlayNetworking.send(new Watch(placement.getId(),true));
                watching = true;
            } else refresh();
            if (waiting) ClientPlayNetworking.send(new DemandQuery(placement.getId()));
        }
        rebuild();
    }

    private void resetRows() {
        offset=0;
        clearAndInit();
    }

    private void refresh() {
        if (client.world != null && ClientPlayNetworking.canSend(Request.ID)) {
            ClientPlayNetworking.send(new Request(Action.READ, placement.getId(), client.world.getRegistryKey().getValue(), BlockPos.ORIGIN));
        }
    }

    void receive(Stock msg) {
        if (placement == null || !msg.placement().equals(placement.getId())) return;
        if (msg.first()) incoming.clear();
        for (var q : msg.items()) incoming.merge(new Key(q.stack()), q.count(), Long::sum);
        if (msg.last()) {
            stock = Map.copyOf(incoming);
            synced = true;
            partial = msg.incomplete();
            rebuild();
        }
    }

    @Override public void tick() {
        if (client.player == null || client.world == null) return;
        var context = LitematicManager.getInstance().getActiveContext();
        if (placement != null && (context == null || context.getSyncmaticManager().getPlacement(placement.getId()) == null)) {
            client.player.sendMessage(Text.literal("该共享投影已移除"), false);
            close();
            return;
        }
        if (waiting && ticks % 100 == 20 && ClientPlayNetworking.canSend(DemandQuery.ID))
            ClientPlayNetworking.send(new DemandQuery(placement.getId()));
        if (requirements != null && !requirements.done) {
            try {
                requirements.advance(client);
                if (requirements.done) rebuild();
            } catch (RuntimeException e) { fail(e); }
        }
        ++ticks;
        if (placement == null) {
            if (ticks % 40 == 0 || observedMarkers != MaterialClient.markers) rebuild();
        } else {
            if (mode!=3 && progress!=null && progress.pending() && (progress.busy() || ticks==1 || ticks%20==0)) {
                try {
                    if (progress.advance(client)) rebuild();
                    else if (!progress.busy()) footer=status();
                }
                catch (RuntimeException e) { progressFailed(e); clearAndInit(); }
            }
            if (!watching && ticks % 40 == 0) refresh();
            if (observedMarkers != MaterialClient.markers || (mode != 3 && ticks % 10 == 0 && updateBag())) rebuild();
        }
    }

    private boolean matches(String s) {
        return query.isBlank() || s.toLowerCase(Locale.ROOT).contains(query.strip().toLowerCase(Locale.ROOT));
    }

    private static String description(ItemStack stack) {
        List<String> details = new ArrayList<>();
        if (stack.contains(DataComponentTypes.CUSTOM_NAME)) details.add(stack.getItem().getName().getString());
        for (var type : List.of(DataComponentTypes.ENCHANTMENTS, DataComponentTypes.STORED_ENCHANTMENTS)) {
            var ench = stack.get(type);
            if (ench != null) for (var key : ench.getEnchantments()) {
                details.add(Enchantment.getName(key, ench.getLevel(key)).getString());
            }
        }
        return String.join(" · ", details);
    }

    private static String location(Marker m) {
        return m.dimension() + "   " + m.pos().toShortString() + "   " + m.player();
    }

    private boolean updateBag() {
        if (!inventory.changed(client.player.getInventory())) return false;
        bag = new Supplies();
        bag.inventory(client.player.getInventory());
        return true;
    }

    private void rebuild() {
        if (client == null || client.player == null) return;
        observedMarkers = MaterialClient.markers;
        if (placement == null) {
            choices.clear();
            var ctx = LitematicManager.getInstance().getActiveContext();
            if (ctx != null) for (var p : ctx.getSyncmaticManager().getAll()) if (matches(p.getName())) choices.add(p);
            choices.sort(Comparator.comparing(ServerPlacement::getName));
        } else {
            marks = MaterialClient.markers.stream().filter(m -> m.placement().equals(placement.getId())
                && (mode != 3 || matches(location(m)))).toList();
            liveCount=0;
            cachedCount=0;
            for (var m: marks) {
                if (m.loaded()) liveCount++;
                else if (m.counted()) cachedCount++;
            }
            rows.clear();
            if (mode != 3) {
                updateBag();
                var scope = current();
                Map<Key,Long> needs = scope != null && scope.done ? scope.demand.counts : Map.of();
                Map<Key,Long> built = progress==null ? Map.of() : progress.placed.counts;
                var filter = MaterialFilter.values()[category];
                Set<Key> keys = needs.keySet();
                if (mode == 2) {
                    keys = new LinkedHashSet<>(stock.keySet());
                    keys.addAll(bag.counts.keySet());
                }
                boolean searching = !query.isBlank();
                for (var k : keys) {
                    var item = k.icon();
                    if (!filter.test(item)) continue;
                    var name = item.getName().getString();
                    var info = description(item);
                    if (searching && !matches(name + " " + info + " " + Registries.ITEM.getId(item.getItem()))) continue;
                    long need = needs.getOrDefault(k,0L);
                    var row = new Row(k, name, info, need, Math.min(need,built.getOrDefault(k,0L)), bag.counts.getOrDefault(k,0L),
                        stock.getOrDefault(k,0L));
                    if (mode==1 && row.missing()==0) continue;
                    boolean show = switch(state) {
                        case 1 -> row.need>0 && row.missing()==0;
                        case 2 -> row.missing()>0;
                        case 3 -> row.placed>0;
                        case 4 -> row.placed<row.need;
                        default -> true;
                    };
                    if (show) rows.add(row);
                }
                Comparator<Row> order = switch(sort) {
                    case 1 -> Comparator.comparingLong(Row::need).reversed();
                    case 2 -> Comparator.comparingLong(Row::placed).reversed();
                    case 3 -> Comparator.<Row>comparingLong(r -> r.box+r.bag).reversed();
                    case 4 -> Comparator.comparing(Row::label);
                    default -> Comparator.comparingLong(Row::missing).reversed();
                };
                rows.sort(order.thenComparing(Row::label).thenComparing(Row::detail));
            }
        }
        clampOffset();
        footer=status();
    }

    private int size() { return placement == null ? choices.size() : mode == 3 ? marks.size() : rows.size(); }
    private int visible() { return Math.max(1,(height-top()-22)/HEIGHT); }
    private void clampOffset() { offset = Math.clamp(offset, 0, Math.max(0,size()-visible())); }

    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        offset -= (int)Math.signum(dy) * Math.max(1,visible()/4);
        clampOffset();
        return true;
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (button == 0 && y >= top() && y < top() + visible()*HEIGHT && x >= 8 && x < width-8) {
            int i = offset + (int)((y-top())/HEIGHT);
            if (i < size() && placement == null) { open(choices.get(i)); return true; }
            if (i < size() && mode == 3 && x > width-59 && ClientPlayNetworking.canSend(Request.ID)) {
                var m = marks.get(i);
                client.setScreen(new ConfirmScreen(accept -> {
                    if (accept && ClientPlayNetworking.canSend(Request.ID))
                        ClientPlayNetworking.send(new Request(Action.REMOVE,m.placement(),m.dimension(),m.pos()));
                    client.setScreen(this);
                }, Text.literal("取消这一格容器的共享标记？"), Text.literal(location(m))));
                return true;
            }
        }
        return super.mouseClicked(x,y,button);
    }

    private void label(DrawContext dc, String text, int x, int y, int color, int max) {
        dc.drawTextWithShadow(textRenderer,textRenderer.trimToWidth(text,Math.max(0,max)),x,y,color);
    }

    private void right(DrawContext dc, String text, int x, int y, int color) {
        dc.drawTextWithShadow(textRenderer,text,x-textRenderer.getWidth(text),y,color);
    }

    private String status() {
        if (placement == null) return "点击投影查看清单";
        if (mode<2 && progress!=null && progress.busy()) return "分批核对已放方块…";
        if (sliced() && mode<2 && current()==null) return "正在统计渲染层…";
        if (!sliced() && !error.isEmpty() && mode < 2) return error;
        if (!sliced() && waiting && mode < 2) return "正在读取服务端材料清单…";
        if (current() != null && !current().done && mode < 2) return "正在统计投影方块和容器…";
        if (!ClientPlayNetworking.canSend(Request.ID)) return "服务端未安装共享材料版，仅计算本地背包";
        if (!synced) return "正在同步容器…";
        if (partial || current() != null && (current().unreadable > 0 || current().demand.incomplete))
            return "部分数据未计入，请检查物品版本或数量";
        String scope = sliced() ? progress.range.label() : fromServer ? "服务端清单" : "本地清单";
        String note = mode==3 ? "" : progress==null ? progressIssue :
            progress.unseen()>0 ? "未核对 "+progress.unseen()+" 区块" : "已核对";
        int rest=marks.size()-liveCount-cachedCount;
        return scope+"  "+note+"  实时 "+liveCount+"  缓存 "+cachedCount+(rest>0 ? "  待读 "+rest : "");
    }

    @Override public void renderBackground(DrawContext dc, int mx, int my, float delta) {
        super.renderBackground(dc,mx,my,delta);
        dc.fillGradient(0, 0, width, height, 0xe20a1722, 0xc30e1824);
        dc.fill(8, height-23, width-8, height-22, 0x605d9aaf);
    }

    @Override public void render(DrawContext dc, int mx, int my, float delta) {
        super.render(dc,mx,my,delta);
        label(dc, placement == null ? "共享投影  /  材料收集清单" : "材料  /  " + placement.getName(),10,10,0xff88f3d5,width-70);
        int col = Math.clamp((width-110)/5, 38, 80);
        int end = width - 15;
        int nameWidth = end - 5*col - 32;
        boolean table = placement != null && mode != 3;
        label(dc, placement == null ? "已共享的投影" : mode == 3 ? "维度    坐标    标记者" : "物品 / 附魔",12,top()-14,0xffb9cedb,table ? nameWidth+16 : width-80);
        if (table) {
            for (int j=0; j<5; j++) right(dc,HEADERS[j],end-(4-j)*col,top()-14,0xffb9cedb);
        }
        ItemStack hover = null;
        String tip = null;
        for (int i=offset; i<Math.min(offset+visible(),size()); i++) {
            int y = top() + (i-offset)*HEIGHT;
            boolean over = my>=y && my<y+HEIGHT && mx>=8 && mx<width-8;
            dc.fill(8,y,width-8,y+HEIGHT-1,over ? 0xca355466 : i%2==0 ? 0xba142634 : 0xba0e1b29);
            if (placement == null) {
                var p = choices.get(i);
                label(dc,p.getName(),14,y+7,0xffffffff,width-95);
                long count = MaterialClient.markerCount(p.getId());
                right(dc,count+" 容器  ›",end,y+7,0xff83efd1);
                if (over) tip = p.getName() + "  " + p.getDimension() + "  " + p.getPosition().toShortString();
            } else if (mode == 3) {
                var mark = marks.get(i);
                label(dc,location(mark),14,y+2,0xffffffff,width-80);
                label(dc,mark.loaded() ? "实时 · 已计入" : mark.counted() ? "未加载 · 已按缓存计入" : "待首次读取 · 暂未计入",
                    14,y+12,mark.loaded()?0xff83efd1:0xffffc879,width-85);
                right(dc,"[移除]",end,y+7,0xffffa899);
                if (over) tip = location(mark);
            } else {
                var row = rows.get(i);
                dc.drawItem(row.key.icon(),12,y+3);
                label(dc,row.label,33,y+(row.detail.isEmpty()?7:2),0xffffffff,nameWidth);
                label(dc,row.detail,33,y+12,0xffd0a8ff,nameWidth);
                for (int j=0; j<5; j++) {
                    long value = switch(j) {
                        case 0 -> row.need;
                        case 1 -> row.placed;
                        case 2 -> row.bag;
                        case 3 -> row.box;
                        default -> row.missing();
                    };
                    String number = j==1 && (progress==null || progress.busy() && progress.placed.counts.isEmpty())
                        ? "—" : String.valueOf(value);
                    int color = switch(j) {
                        case 1 -> 0xff88f3d5;
                        case 3 -> 0xff83dbff;
                        case 4 -> value>0 ? 0xffff9485 : 0xff86edba;
                        default -> 0xffe4e9ed;
                    };
                    right(dc,number,end-(4-j)*col,y+7,color);
                }
                if (over && mx < end - 5*col) hover = row.key.icon();
            }
        }
        if (size() == 0) dc.drawCenteredTextWithShadow(textRenderer,
            mode == 3 ? "暂无标记，点击「选择容器」" : mode == 1 && category==0 && state==0 && query.isEmpty() && current()!=null && current().done
                && !current().demand.counts.isEmpty() && !current().demand.incomplete && current().unreadable==0 && synced && !partial
                ? "材料已备齐" : "暂无条目",width/2,top()+8,0xffb9cedb);
        label(dc,footer,10,height-16,0xffc4dbe5,width-92);
        right(dc,(size()==0?0:offset+1)+"–"+Math.min(offset+visible(),size())+" / "+size(),end,height-16,0xffb3cede);
        if (hover != null) dc.drawItemTooltip(textRenderer,hover,mx,my);
        if (tip != null) dc.drawTooltip(textRenderer,Text.literal(tip),mx,my);
    }
}
