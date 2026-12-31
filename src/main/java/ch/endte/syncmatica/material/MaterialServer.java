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
    private static Markers previous;

    public static void init() {
        DemandService.init();
        PayloadTypeRegistry.playC2S().register(Request.ID, Request.CODEC);
        PayloadTypeRegistry.playS2C().register(Markers.ID, Markers.CODEC);
        PayloadTypeRegistry.playS2C().register(Stock.ID, Stock.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(Request.ID, (request, ctx) -> handle(ctx.player(), request));
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            var id = handler.player.getUuid();
            synced.remove(id);
            nextRead.remove(id);
            nextEdit.remove(id);
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            nextRead.clear();
            nextEdit.clear();
            synced.clear();
            previous = null;
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            if (server.getTicks() % 20 == 0) publish(server);
        });
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> publish(server));
        ServerBlockEntityEvents.BLOCK_ENTITY_UNLOAD.register((entity, world) -> {
            if (!(entity instanceof Inventory inv) || !safe(inv)) return;
            var saved = SupplyState.get(world.getServer());
            for (var point : saved.marks.keySet()) {
                if (point.pos().equals(entity.getPos()) && point.dimension().equals(world.getRegistryKey().getValue())
                    && saved.marks.get(point).block().equals(Registries.BLOCK.getId(entity.getCachedState().getBlock()))) {
                    saved.capture(point, inv);
                }
            }
        });
        PlayerBlockBreakEvents.AFTER.register((world, player, pos, state, entity) -> {
            if (!(world instanceof ServerWorld sw) || !(entity instanceof Inventory)) return;
            var saved = SupplyState.get(sw.getServer());
            if (saved.marks.keySet().removeIf(p -> p.dimension().equals(sw.getRegistryKey().getValue()) && p.pos().equals(pos))) {
                saved.markDirty();
                saved.snapshots.keySet().retainAll(saved.marks.keySet());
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

    private static void publish(MinecraftServer server) {
        var context = Syncmatica.getContext(Syncmatica.SERVER_CONTEXT);
        if (context == null || !context.isStarted()) return;
        var state = SupplyState.get(server);
        List<Marker> markers = new ArrayList<>();
        var it = state.marks.entrySet().iterator();
        while (it.hasNext()) {
            var entry = it.next();
            var point = entry.getKey();
            var owner = entry.getValue();
            var w = dimension(server, point.dimension());
            var chunk = w == null ? null : w.getChunkManager().getWorldChunk(point.pos().getX() >> 4, point.pos().getZ() >> 4);
            boolean loaded = chunk != null;
            var entity = loaded ? chunk.getBlockEntity(point.pos()) : null;
            if (placement(point.placement()) == null || loaded &&
                (!(entity instanceof Inventory inv) || !safe(inv)
                    || !Registries.BLOCK.getId(chunk.getBlockState(point.pos()).getBlock()).equals(owner.block()))) {
                it.remove();
                state.markDirty();
                state.snapshots.remove(point);
                continue;
            }
            if (loaded) state.capture(point, (Inventory)entity);
            markers.add(new Marker(point.placement(), point.dimension(), point.pos(), owner.name(), loaded,
                state.snapshots.containsKey(point)));
        }
        var snapshot = new Markers(List.copyOf(markers));
        boolean changed = !snapshot.equals(previous);
        previous = snapshot;
        for (var player : server.getPlayerManager().getPlayerList()) {
            if (ServerPlayNetworking.canSend(player, Markers.ID) && (synced.add(player.getUuid()) || changed)) {
                ServerPlayNetworking.send(player, snapshot);
            }
        }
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
                sendStock(player, r.placement(), SupplyState.get(server).total(r.placement()));
            }
            return;
        }
        if (player.isSpectator()) return;
        var saved = SupplyState.get(server);
        if (r.action() == Action.REMOVE) {
            var point = new Point(r.placement(), r.dimension(), r.pos());
            var owner = saved.marks.get(point);
            if (owner == null) return;
            if (!owner.uuid().equals(player.getUuid()) && !player.hasPermissionLevel(2)
                && !placement.getOwner().uuid.equals(player.getUuid())) {
                feedback(player, "仅标记者、投影所有者或管理员可取消标记。");
                return;
            }
            saved.marks.remove(point);
            saved.snapshots.remove(point);
            feedback(player, "已移除 " + point.pos().toShortString());
        } else {
            String result = select(player, r, saved);
            if (result != null) {
                feedback(player, result);
                return;
            }
            feedback(player, "已加入「" + placement.getName() + "」并向全服公开标记和材料统计。");
        }
        saved.markDirty();
        publish(server);
    }

    static String select(ServerPlayerEntity player, Request r, SupplyState saved) {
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
        if (pending.isEmpty()) return "该容器已经计入，无需重复添加。";
        if (saved.marks.size() + pending.size() > 512 ||
            saved.marks.keySet().stream().filter(p -> p.placement().equals(r.placement())).count() + pending.size() > 64)
            return "标记达到上限（每投影 64 格，全服 512 格）。";
        saved.marks.putAll(pending);
        return null;
    }

    private static void sendStock(ServerPlayerEntity player, UUID id, Supplies supplies) {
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
                    ServerPlayNetworking.send(player, new Stock(id, first, false, incomplete, List.copyOf(batch)));
                    first = false;
                    batch.clear();
                }
                batch.add(new Quantity(stack, entry.getValue()));
            }
            ServerPlayNetworking.send(player, new Stock(id, first, true, incomplete, List.copyOf(batch)));
        } finally {
            scratch.release();
        }
    }
}
