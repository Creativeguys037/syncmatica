package ch.endte.syncmatica.material.client;

import ch.endte.syncmatica.litematica.LitematicManager;
import ch.endte.syncmatica.material.MaterialPackets.*;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.*;
import net.fabricmc.fabric.api.client.rendering.v1.*;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.gui.screen.ingame.HandledScreen;
import net.minecraft.client.render.RenderLayer;
import net.minecraft.client.render.WorldRenderer;
import net.minecraft.text.Text;
import net.minecraft.util.ActionResult;
import net.minecraft.util.math.*;
import net.minecraft.util.hit.BlockHitResult;
import java.util.*;

public final class MaterialClient implements ClientModInitializer {
    static List<Marker> markers = List.of();
    private record Outline(Marker marker, Box box) {}
    private static final Map<net.minecraft.util.Identifier,List<Outline>> outlines = new HashMap<>();
    private static final Map<UUID,Integer> counts = new HashMap<>();
    private static List<Outline> lastShapes;
    private static final List<Outline> nearby = new ArrayList<>();
    private static int cellX,cellY,cellZ;

    // A 16-block cell has a half diagonal below 14 blocks. Keep an extra margin for the whole cell.
    private static List<Outline> candidates(List<Outline> shapes, Vec3d camera) {
        if (shapes.size()<=32) return shapes;
        int x=MathHelper.floor(camera.x)>>4, y=MathHelper.floor(camera.y)>>4, z=MathHelper.floor(camera.z)>>4;
        if (shapes!=lastShapes || x!=cellX || y!=cellY || z!=cellZ) {
            lastShapes=shapes;
            cellX=x; cellY=y; cellZ=z;
            nearby.clear();
            var center = new Vec3d(x*16+8,y*16+8,z*16+8);
            for (var shape : shapes) {
                if (shape.marker.pos().isWithinDistance(center,112)) nearby.add(shape);
            }
        }
        return nearby;
    }

    static int markerCount(UUID id) { return counts.getOrDefault(id,0); }

    private static void setMarkers(List<Marker> entries) {
        markers = entries;
        lastShapes=null;
        nearby.clear();
        outlines.clear();
        counts.clear();
        var seen = new HashSet<GlobalPos>();
        for (var m : entries) {
            counts.merge(m.placement(),1,Integer::sum);
            var key = net.minecraft.registry.RegistryKey.of(net.minecraft.registry.RegistryKeys.WORLD,m.dimension());
            if (seen.add(GlobalPos.create(key,m.pos())))
                outlines.computeIfAbsent(m.dimension(), ignored -> new ArrayList<>())
                    .add(new Outline(m,new Box(m.pos()).expand(0.006)));
        }
    }

    private static UUID selecting;
    private static BlockPos target;
    private static int timeout;

    @Override public void onInitializeClient() {
        if (!FabricLoader.getInstance().isModLoaded("litematica")) return;
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientWorldEvents.AFTER_CLIENT_WORLD_CHANGE.register(
            (client,world) -> BuildProgress.clear());
        net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientChunkEvents.CHUNK_LOAD.register(
            (world,chunk) -> BuildProgress.changed(world,chunk.getPos().toLong()));
        ClientPlayNetworking.registerGlobalReceiver(Markers.ID, (msg, ctx) -> setMarkers(msg.entries()));
        ClientPlayNetworking.registerGlobalReceiver(DemandPart.ID, (msg, ctx) -> {
            if (ctx.client().currentScreen instanceof MaterialScreen screen) screen.receive(msg);
        });
        ClientPlayNetworking.registerGlobalReceiver(Stock.ID, (msg, ctx) -> {
            if (ctx.client().currentScreen instanceof MaterialScreen screen) screen.receive(msg);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            setMarkers(List.of());
            BuildProgress.clear();
            MaterialScreen.resetCache();
            selecting = null;
            target = null;
        });
        UseBlockCallback.EVENT.register((player, world, hand, hit) -> {
            if (world.isClient && selecting != null) {
                target = hit.getBlockPos().toImmutable();
                timeout = 60;
            }
            return ActionResult.PASS;
        });
        ClientTickEvents.END_CLIENT_TICK.register(MaterialClient::tick);
        WorldRenderEvents.AFTER_ENTITIES.register(MaterialClient::outline);
    }

    static void select(UUID id) {
        var mc = MinecraftClient.getInstance();
        selecting = id;
        target = null;
        timeout = 400;
        mc.setScreen(null);
        mc.player.sendMessage(Text.literal("右键容器可公开标记和库存，再选同一容器可取消标记。Esc 退出。"), false);
    }

    private static void tick(MinecraftClient mc) {
        if (mc.player == null || mc.world == null) return;
        if (selecting == null) {
            if (!markers.isEmpty() && mc.player.age % 15 == 0 && mc.currentScreen == null &&
                mc.crosshairTarget instanceof BlockHitResult hit && hit.getType() == net.minecraft.util.hit.HitResult.Type.BLOCK) {
                for (var shape : outlines.getOrDefault(mc.world.getRegistryKey().getValue(),List.of())) {
                    var m = shape.marker();
                    if (!m.pos().equals(hit.getBlockPos())) continue;
                    var context = LitematicManager.getInstance().getActiveContext();
                    var placement = context == null ? null : context.getSyncmaticManager().getPlacement(m.placement());
                    mc.player.sendMessage(Text.literal("§b共享材料 §f" + (placement == null ? "" : placement.getName())
                        + "  §7标记者 " + m.player()), true);
                    break;
                }
            }
            return;
        }
        if (target != null && mc.currentScreen instanceof HandledScreen<?> &&
            mc.player.currentScreenHandler != mc.player.playerScreenHandler) {
            if (ClientPlayNetworking.canSend(Request.ID)) {
                ClientPlayNetworking.send(new Request(Action.ADD, selecting, mc.world.getRegistryKey().getValue(), target));
            }
            selecting = null;
            target = null;
        } else if (--timeout <= 0 || mc.currentScreen != null) {
            mc.player.sendMessage(Text.literal("已取消选择容器"), true);
            selecting = null;
            target = null;
        } else if (timeout % 10 == 0) {
            mc.player.sendMessage(Text.literal("§b共享材料  §f右键标记 / 取消标记  §7Esc 取消"), true);
        }
    }

    private static void outline(WorldRenderContext ctx) {
        var mc = MinecraftClient.getInstance();
        if (markers.isEmpty() || mc.world == null || mc.player == null || mc.options.hudHidden
            || ctx.matrixStack() == null || ctx.consumers() == null) return;
        var camera = ctx.camera().getPos();
        var shapes = outlines.get(mc.world.getRegistryKey().getValue());
        if (shapes == null) return;
        shapes = candidates(shapes,camera);
        net.minecraft.client.render.VertexConsumer lines = null;
        for (int i = 0; i < shapes.size(); i++) {
            var shape = shapes.get(i);
            var pos = shape.marker().pos();
            var box = shape.box();
            if (!pos.isWithinDistance(camera,96) || (ctx.frustum()!=null && !ctx.frustum().isVisible(box))
                || !mc.world.isChunkLoaded(pos)) continue;
            if (lines == null) lines = ctx.consumers().getBuffer(RenderLayer.getLines());
            WorldRenderer.drawBox(ctx.matrixStack(),lines,
                box.minX-camera.x,box.minY-camera.y,box.minZ-camera.z,
                box.maxX-camera.x,box.maxY-camera.y,box.maxZ-camera.z,0.15f,1f,0.83f,1f);
        }
    }
}
