package ch.endte.syncmatica.material;

import ch.endte.syncmatica.Syncmatica;
import ch.endte.syncmatica.data.ServerPlacement;
import ch.endte.syncmatica.material.MaterialPackets.*;
import ch.endte.syncmatica.material.SupplyState.*;
import io.netty.buffer.Unpooled;
import net.fabricmc.fabric.api.event.lifecycle.v1.*;
import net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.block.ChestBlock;
import net.minecraft.block.enums.ChestType;
import net.minecraft.inventory.*;
import net.minecraft.item.ItemStack;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.registry.*;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import java.util.*;

public final class MaterialServer {
    private static final Map<UUID,Integer> nextRead = new HashMap<>();
    private static final Map<UUID,Integer> nextEdit = new HashMap<>();
    private static final Set<UUID> synced = new HashSet<>();
    private static final Map<UUID,WorldLabels> labels = new HashMap<>();
    private static final Map<UUID,UUID> watching = new HashMap<>();
    private static final Map<UUID,Supplies> delivered = new HashMap<>();
    private static final Set<Point> loaded = new HashSet<>();
    private static boolean markersDirty = true;
    private static boolean pendingWatch;
    private static Markers previous = new Markers(List.of());

    public static void init() {
        DemandService.init();
        PayloadTypeRegistry.playC2S().register(Watch.ID,Watch.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Watch.ID,(msg,ctx) -> {
            UUID user = ctx.player().getUuid();
            if (msg.open() && placement(msg.placement()) != null) {
                watching.put(user,msg.placement());
                delivered.remove(user);
                pendingWatch = true;
            } else if (!msg.open() && watching.remove(user,msg.placement())) {
                delivered.remove(user);
            }
        });
        PayloadTypeRegistry.playC2S().register(Request.ID, Request.CODEC);
        PayloadTypeRegistry.playS2C().register(Markers.ID, Markers.CODEC);
        PayloadTypeRegistry.playS2C().register(Stock.ID, Stock.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Request.ID, (request, ctx) -> handle(ctx.player(), request));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            var id = handler.player.getUuid();
            synced.remove(id);
            labels.remove(id);
            watching.remove(id);
            delivered.remove(id);
            nextRead.remove(id);
            nextEdit.remove(id);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            nextRead.clear();
            nextEdit.clear();
            synced.clear();
            previous = new Markers(List.of());
            markersDirty = true;
            pendingWatch = false;
            labels.clear();
            loaded.clear();
            watching.clear();
            delivered.clear();
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTicks() % 20 == 0 || pendingWatch && server.getTicks() % 5 == 0) {
                pendingWatch = false;
                publish(server,false);
            }
        });
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> publish(server,true));
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity, world) -> {
            if (!(entity instanceof Inventory inv) || !safe(inv)) return;
            var saved = SupplyState.get(world.getServer());
            for (var point : saved.at(entity.getPos())) {
                if (point.pos().equals(entity.getPos()) && point.dimension().equals(world.getRegistryKey().getValue())
                    && saved.marks.get(point).block().equals(Registries.BLOCK.getId(entity.getCachedState().getBlock()))) {
                    saved.capture(point, inv);
                    saved.forget(point);
                    if (loaded.remove(point)) markersDirty = true;
                }
            }
        });
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, entity) -> {
            if (!(world instanceof ServerWorld sw) || !(entity instanceof Inventory)) return;
            var saved = SupplyState.get(sw.getServer());
            if (!(state.getBlock() instanceof net.minecraft.block.BlockEntityProvider)) return;
            for (var point : List.copyOf(saved.at(pos))) {
                if (point.dimension().equals(sw.getRegistryKey().getValue())) remove(saved,point);
            }
        });
    }

    private static ServerPlacement placement(UUID id) {
        var context = Syncmatica.getContext(Syncmatica.SERVER_CONTEXT);
        return context == null || !context.isStarted() ? null : context.getSyncmaticManager().getPlacement(id);
    }

    private static ServerWorld dimension(MinecraftServer server, Identifier id) {
        return server.getWorld(RegistryKey.of(RegistryKeys.WORLD, id));
    }

    private static boolean available(ServerWorld world, BlockPos pos) {
        return world != null && world.isChunkLoaded(pos) && !world.isOutOfHeightLimit(pos);
    }

    private static boolean safe(Inventory inventory) {
        return !(inventory instanceof LootableInventory loot) || loot.getLootTable() == null;
    }

    private static void remove(SupplyState state, Point point) {
        state.remove(point);
        loaded.remove(point);
        markersDirty = true;
    }

    // Check presence without acquiring tickets. Idle inventories are read only on load, save or unload.
    private static void publish(MinecraftServer server, boolean saving) {
        var context = Syncmatica.getContext(Syncmatica.SERVER_CONTEXT);
        if (context == null || !context.isStarted()) return;
        var state = SupplyState.get(server);
        if (state.marks.isEmpty() && previous.entries().isEmpty() && watching.isEmpty()) return;
        List<Point> stale = null;
        Set<UUID> active = watching.isEmpty() ? Set.of() : new HashSet<>(watching.values());
        for (var entry : state.marks.entrySet()) {
            var point = entry.getKey();
            var w = dimension(server, point.dimension());
            var chunk = w == null ? null : w.getChunkManager().getWorldChunk(point.pos().getX() >> 4,point.pos().getZ() >> 4);
            var entity = chunk == null ? null : chunk.getBlockEntity(point.pos());
            if (placement(point.placement()) == null || chunk != null &&
                (!(entity instanceof Inventory inv) || !safe(inv)
                || !Registries.BLOCK.getId(chunk.getBlockState(point.pos()).getBlock()).equals(entry.getValue().block()))) {
                if (stale == null) stale = new ArrayList<>();
                stale.add(point);
                continue;
            }
            if (chunk == null) {
                if (loaded.remove(point)) {
                    state.forget(point);
                    markersDirty = true;
                }
                continue;
            }
            boolean first = loaded.add(point);
            if (first) markersDirty = true;
            if (active.contains(point.placement())) state.observe(point,(Inventory)entity);
            else {
                state.forget(point);
                if (saving || first) state.capture(point,(Inventory)entity);
            }
        }
        if (stale != null) for (var point : stale) remove(state,point);
        if (markersDirty) {
            var markers = new ArrayList<Marker>(state.marks.size());
            state.marks.forEach((point,owner) -> markers.add(new Marker(point.placement(),point.dimension(),point.pos(),
                owner.name(),loaded.contains(point),state.snapshots.containsKey(point))));
            previous = new Markers(List.copyOf(markers));
            markersDirty = false;
            synced.clear();
        }
        Map<UUID,List<Stock>> outgoing = null;
        for (var player : server.getPlayerManager().getPlayerList()) {
            UUID user = player.getUuid();
            if (ServerPlayNetworking.canSend(player, Markers.ID)) {
                var old = labels.remove(user);
                if (old != null) old.clear(player);
                if (synced.add(user)) ServerPlayNetworking.send(player,previous);
            } else if (!previous.entries().isEmpty() || labels.containsKey(user)) {
                labels.computeIfAbsent(user,ignored -> new WorldLabels()).update(player,previous);
            }
            UUID viewed = watching.get(user);
            if (viewed == null) continue;
            if (placement(viewed) == null || !ServerPlayNetworking.canSend(player,Stock.ID)) {
                watching.remove(user);
                delivered.remove(user);
                continue;
            }
            Supplies total = state.total(viewed);
            if (delivered.get(user) == total) continue;
            if (outgoing == null) outgoing = new HashMap<>();
            var packets = outgoing.computeIfAbsent(viewed,id -> stockPackets(player,id,total));
            for (var packet : packets) ServerPlayNetworking.send(player,packet);
            delivered.put(user,total);
        }
    }

    private static boolean mayRemove(ServerPlayerEntity player, ServerPlacement placement, Owner owner) {
        return owner.uuid().equals(player.getUuid()) || player.hasPermissionLevel(2)
            || placement.getOwner().uuid.equals(player.getUuid());
    }

    private static void feedback(ServerPlayerEntity player, String message) {
        player.sendMessage(Text.literal("[共享材料] " + message), false);
    }

    private static void handle(ServerPlayerEntity player, Request r) {
        var server = player.getServerWorld().getServer();
        int now = server.getTicks();
        var limiter = r.action() == Action.READ ? nextRead : nextEdit;
        if (now < limiter.getOrDefault(player.getUuid(), 0)) return;
        limiter.put(player.getUuid(), now + (r.action() == Action.READ ? 15 : 3));
        var placement = placement(r.placement());
        if (placement == null) {
            feedback(player, "找不到该共享投影，请重新打开列表。");
            return;
        }
        if (r.action() == Action.READ) {
            if (ServerPlayNetworking.canSend(player, Stock.ID)) {
                // Version 2 clients still poll. Limit this path to the requested placement.
                var state = SupplyState.get(server);
                for (var point : loaded) {
                    if (!point.placement().equals(r.placement())) continue;
                    var world = dimension(server,point.dimension());
                    var chunk = world == null ? null : world.getChunkManager().getWorldChunk(point.pos().getX()>>4,point.pos().getZ()>>4);
                    if (chunk != null && chunk.getBlockEntity(point.pos()) instanceof Inventory inv && safe(inv)
                        && Registries.BLOCK.getId(chunk.getBlockState(point.pos()).getBlock()).equals(state.marks.get(point).block()))
                        state.capture(point,inv);
                }
                for (var packet : stockPackets(player,r.placement(),state.total(r.placement()))) ServerPlayNetworking.send(player,packet);
            }
            return;
        }
        if (player.isSpectator()) return;
        var saved = SupplyState.get(server);
        if (r.action() == Action.REMOVE) {
            var point = new Point(r.placement(), r.dimension(), r.pos());
            var owner = saved.marks.get(point);
            if (owner == null) return;
            if (!mayRemove(player,placement,owner)) {
                feedback(player, "仅标记者、投影所有者或管理员可取消标记。");
                return;
            }
            remove(saved,point);
            feedback(player, "已移除 " + point.pos().toShortString());
        } else {
            boolean wasSelected = saved.marks.containsKey(new Point(r.placement(),r.dimension(),r.pos()));
            String result = select(player, r, saved, placement);
            if (result != null) {
                feedback(player, result);
                return;
            }
            feedback(player, wasSelected ? "已取消「" + placement.getName() + "」的容器标记。" : "已加入「" + placement.getName() + "」并向全服公开标记和材料统计。");
        }
        saved.markDirty();
        markersDirty = true;
        publish(server,false);
    }

    static String select(ServerPlayerEntity player, Request r, SupplyState saved, ServerPlacement placement) {
        var world = player.getServerWorld();
        var pos = r.pos();
        var handler = player.currentScreenHandler;
        if (!world.getRegistryKey().getValue().equals(r.dimension()) || !player.canInteractWithBlockAt(pos, 1.0)
            || !available(world, pos) || handler == player.playerScreenHandler || !handler.canUse(player)) {
            return "请靠近并正常打开要共享的容器。";
        }
        var positions = new ArrayList<BlockPos>();
        positions.add(pos);
        var state = world.getBlockState(pos);
        if (state.getBlock() instanceof ChestBlock && state.get(ChestBlock.CHEST_TYPE) != ChestType.SINGLE) {
            positions.add(pos.offset(ChestBlock.getFacing(state)));
        }
        var pending = new LinkedHashMap<Point, Owner>();
        for (var p : positions) {
            if (!available(world,p) || !(world.getBlockEntity(p) instanceof Inventory inv) || !safe(inv)
                || handler.slots.stream().noneMatch(s -> s.inventory == inv ||
                    s.inventory instanceof DoubleInventory pair && pair.isPart(inv))) {
                return "只能选择当前已打开的实体容器，末影箱和虚拟菜单不计入。";
            }
            var point = new Point(r.placement(), r.dimension(), p);
            if (!saved.marks.containsKey(point)) {
                pending.put(point, new Owner(player.getUuid(), player.getGameProfile().getName(),
                    Registries.BLOCK.getId(world.getBlockState(p).getBlock())));
            }
        }
        // Only selection mode toggles. An ordinary right click never changes sharing.
        if (saved.marks.containsKey(new Point(r.placement(),r.dimension(),pos))) {
            var cancel = new ArrayList<Point>();
            for (var p : positions) {
                var point = new Point(r.placement(),r.dimension(),p);
                var owner = saved.marks.get(point);
                if (owner == null) continue;
                if (!mayRemove(player,placement,owner)) return "仅标记者、投影所有者或管理员可取消标记。";
                cancel.add(point);
            }
            for (var point : cancel) remove(saved,point);
            return null;
        }
        if (saved.marks.size() + pending.size() > 512 ||
            saved.marks.keySet().stream().filter(p -> p.placement().equals(r.placement())).count() + pending.size() > 64)
            return "标记达到上限（每投影 64 格，全服 512 格）。";
        pending.forEach(saved::add);
        return null;
    }

    private static List<Stock> stockPackets(ServerPlayerEntity player, UUID id, Supplies supplies) {
        List<Stock> packets = new ArrayList<>();
        List<Quantity> batch = new ArrayList<>();
        boolean first = true, incomplete = supplies.incomplete;
        var scratch = new RegistryByteBuf(Unpooled.buffer(), player.getRegistryManager());
        int budget = 1_000_000;
        try {
            for (var entry : supplies.counts.entrySet()) {
                scratch.clear();
                var stack = entry.getKey().icon();
                try {
                    ItemStack.PACKET_CODEC.encode(scratch, stack);
                } catch (RuntimeException e) {
                    incomplete = true;
                    continue;
                }
                int size = scratch.readableBytes() + 10;
                if (size > 16384 || size > budget) {
                    incomplete = true;
                    continue;
                }
                budget -= size;
                if (batch.size() == 32) {
                    packets.add(new Stock(id, first, false, incomplete, List.copyOf(batch)));
                    first = false;
                    batch.clear();
                }
                batch.add(new Quantity(stack, entry.getValue()));
            }
            packets.add(new Stock(id, first, true, incomplete, List.copyOf(batch)));
            return packets;
        } finally {
            scratch.release();
        }
    }
}
