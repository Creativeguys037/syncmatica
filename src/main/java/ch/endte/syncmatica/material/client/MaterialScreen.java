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
    private static final int TOP = 68, HEIGHT = 23;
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
    private record Row(Key key, String label, String detail, long need, long bag, long box) {
        long missing() { return Math.max(0, need-bag-box); }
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
            requirements = views.get(view);
            if (requirements != null) fromServer = true;
            else if (ClientPlayNetworking.canSend(DemandQuery.ID)) waiting = true;
            else useLocal();
        }
    }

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
            if (ClientPlayNetworking.canSend(Watch.ID)) {
                if (!watching) ClientPlayNetworking.send(new Watch(placement.getId(),true));
                watching = true;
            } else refresh();
            if (waiting) ClientPlayNetworking.send(new DemandQuery(placement.getId()));
        }
        rebuild();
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
            rows.clear();
            if (mode != 3) {
                updateBag();
                Map<Key,Long> needs = requirements != null && requirements.done ? requirements.demand.counts : Map.of();
                Set<Key> keys = new LinkedHashSet<>();
                if (mode == 2) {
                    keys.addAll(stock.keySet());
                    keys.addAll(bag.counts.keySet());
                } else keys.addAll(needs.keySet());
                for (var k : keys) {
                    var item = k.icon();
                    var name = item.getName().getString();
                    var info = description(item);
                    if (!matches(name + " " + info + " " + Registries.ITEM.getId(item.getItem()))) continue;
                    var row = new Row(k, name, info, needs.getOrDefault(k,0L), bag.counts.getOrDefault(k,0L),
                        stock.getOrDefault(k,0L));
                    if (mode != 1 || row.missing() > 0) rows.add(row);
                }
                rows.sort(Comparator.comparingLong(Row::missing).reversed().thenComparing(Row::label).thenComparing(Row::detail));
            }
        }
        clampOffset();
    }

    private int size() { return placement == null ? choices.size() : mode == 3 ? marks.size() : rows.size(); }
    private int visible() { return Math.max(1,(height-TOP-22)/HEIGHT); }
    private void clampOffset() { offset = Math.clamp(offset, 0, Math.max(0,size()-visible())); }

    @Override public boolean mouseScrolled(double x,double y,double dx,double dy) {
        offset -= (int)Math.signum(dy) * Math.max(1,visible()/4);
        clampOffset();
        return true;
    }

    @Override public boolean mouseClicked(double x, double y, int button) {
        if (button == 0 && y >= TOP && y < TOP + visible()*HEIGHT && x >= 8 && x < width-8) {
            int i = offset + (int)((y-TOP)/HEIGHT);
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
        if (!error.isEmpty() && mode < 2) return error;
        if (waiting && mode < 2) return "正在读取服务端材料清单…";
        if (requirements != null && !requirements.done && mode < 2) return "正在统计投影方块和容器…";
        if (!ClientPlayNetworking.canSend(Request.ID)) return "服务端未安装共享材料版，仅计算本地背包";
        if (!synced) return "正在同步容器…";
        if (partial || requirements != null && (requirements.unreadable > 0 || requirements.demand.incomplete))
            return "部分数据未计入，请检查物品版本或数量";
        long loaded = marks.stream().filter(Marker::loaded).count();
        long counted = marks.stream().filter(Marker::counted).count();
        return (fromServer ? "服务端清单" : "本地清单") + "  实时 " + loaded + "  缓存 " + (counted-loaded)
            + (counted < marks.size() ? "  待首次读取 " + (marks.size()-counted) : "");
    }

    @Override public void renderBackground(DrawContext dc, int mx, int my, float delta) {
        super.renderBackground(dc,mx,my,delta);
        dc.fillGradient(0, 0, width, height, 0xe20a1722, 0xc30e1824);
        dc.fill(8, height-23, width-8, height-22, 0x605d9aaf);
    }

    @Override public void render(DrawContext dc, int mx, int my, float delta) {
        super.render(dc,mx,my,delta);
        label(dc, placement == null ? "共享投影  /  材料收集清单" : "材料  /  " + placement.getName(),10,10,0xff88f3d5,width-70);
        int col = Math.clamp((width-110)/4, 42, 84);
        int end = width - 15;
        int nameWidth = end - 4*col - 32;
        boolean table = placement != null && mode != 3;
        label(dc, placement == null ? "已共享的投影" : mode == 3 ? "维度    坐标    标记者" : "物品 / 附魔",12,54,0xffb9cedb,width-80);
        if (table) {
            String[] headers = {"需求","背包","容器","还缺"};
            for (int j=0; j<4; j++) right(dc,headers[j],end-(3-j)*col,54,0xffb9cedb);
        }
        ItemStack hover = null;
        String tip = null;
        for (int i=offset; i<Math.min(offset+visible(),size()); i++) {
            int y = TOP + (i-offset)*HEIGHT;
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
                long[] values = {row.need,row.bag,row.box,row.missing()};
                for (int j=0; j<4; j++) {
                    String number = String.valueOf(values[j]);
                    int color = j==3 ? (row.missing()>0 ? 0xffff9485 : 0xff86edba) : j==2 ? 0xff83dbff : 0xffe4e9ed;
                    right(dc,number,end-(3-j)*col,y+7,color);
                }
                if (over && mx < end - 4*col) hover = row.key.icon();
            }
        }
        if (size() == 0) dc.drawCenteredTextWithShadow(textRenderer,
            mode == 3 ? "暂无标记，点击「选择容器」" : mode == 1 && query.isEmpty() && requirements != null && requirements.done && synced && !partial
                ? "材料已备齐" : "暂无条目",width/2,TOP+8,0xffb9cedb);
        label(dc,status(),10,height-16,0xffc4dbe5,width-92);
        right(dc,(size()==0?0:offset+1)+"–"+Math.min(offset+visible(),size())+" / "+size(),end,height-16,0xffb3cede);
        if (hover != null) dc.drawItemTooltip(textRenderer,hover,mx,my);
        if (tip != null) dc.drawTooltip(textRenderer,Text.literal(tip),mx,my);
    }
}
