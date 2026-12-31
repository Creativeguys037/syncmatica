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
    private static UUID selecting;
    private static BlockPos target;
    private static int timeout;

    @Override public void onInitializeClient() {
        if (!FabricLoader.getInstance().isModLoaded("litematica")) return;
        ClientPlayNetworking.registerGlobalReceiver(Markers.ID, (msg, ctx) -> markers = msg.entries());
        ClientPlayNetworking.registerGlobalReceiver(DemandPart.ID, (msg, ctx) -> {
            if (ctx.client().currentScreen instanceof MaterialScreen screen) screen.receive(msg);
        });
        ClientPlayNetworking.registerGlobalReceiver(Stock.ID, (msg, ctx) -> {
            if (ctx.client().currentScreen instanceof MaterialScreen screen) screen.receive(msg);
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> {
            markers = List.of();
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
        mc.player.sendMessage(Text.literal("右键打开下一个容器，将公开坐标和材料统计。按 Esc 取消。"), false);
    }

    private static void tick(MinecraftClient mc) {
        if (selecting == null || mc.player == null || mc.world == null) return;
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
            mc.player.sendMessage(Text.literal("§b共享材料  §f右键打开容器以公开标记  §7Esc 取消"), true);
        }
    }

    private static void outline(WorldRenderContext ctx) {
        var mc = MinecraftClient.getInstance();
        if (markers.isEmpty() || mc.world == null || mc.player == null || mc.options.hudHidden
            || ctx.matrixStack() == null || ctx.consumers() == null) return;
        var camera = ctx.camera().getPos();
        var seen = new HashSet<BlockPos>();
        for (var m : markers) {
            if (!m.dimension().equals(mc.world.getRegistryKey().getValue())
                || !m.pos().isWithinDistance(camera, 96) || !seen.add(m.pos()) || !mc.world.isChunkLoaded(m.pos())) continue;
            var box = new Box(m.pos()).expand(0.006).offset(-camera.x, -camera.y, -camera.z);
            WorldRenderer.drawBox(ctx.matrixStack(), ctx.consumers().getBuffer(RenderLayer.getLines()), box,
                0.15f, 1f, 0.83f, 1f);
            if (selecting == null && mc.crosshairTarget instanceof BlockHitResult hit && hit.getBlockPos().equals(m.pos())
                && mc.player.age % 15 == 0 && mc.currentScreen == null) {
                var context = LitematicManager.getInstance().getActiveContext();
                var placement = context == null ? null : context.getSyncmaticManager().getPlacement(m.placement());
                if (placement != null) mc.player.sendMessage(Text.literal("§b共享材料 §f" + placement.getName()
                    + "  §7标记者 " + m.player()), true);
            }
        }
    }
}
