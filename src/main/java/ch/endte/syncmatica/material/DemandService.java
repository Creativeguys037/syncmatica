package ch.endte.syncmatica.material;

import ch.endte.syncmatica.Syncmatica;
import ch.endte.syncmatica.material.MaterialPackets.*;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.networking.v1.*;
import net.minecraft.server.network.ServerPlayerEntity;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;

/** A single worker shares a first calculation across readers. Only the server's own file is trusted. */
final class DemandService {
    private static final Map<UUID, CompletableFuture<byte[]>> pending = new HashMap<>();
    private static final Map<UUID, Integer> limit = new HashMap<>();
    private static final Map<UUID, byte[]> recent = new LinkedHashMap<>(16,0.75f,true);
    private static ExecutorService worker;

    static void init() {
        PayloadTypeRegistry.playC2S().register(DemandQuery.ID,DemandQuery.CODEC);
        PayloadTypeRegistry.playS2C().register(DemandPart.ID,DemandPart.CODEC);
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            worker = Executors.newSingleThreadExecutor(task -> {
                var t = new Thread(task,"Syncmatica material index");
                t.setDaemon(true);
                return t;
            });
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            if (worker != null) worker.shutdownNow();
            pending.clear();
            recent.clear();
            limit.clear();
        });
        ServerPlayConnectionEvents.DISCONNECT.register((h,s) -> limit.remove(h.player.getUuid()));
        ServerPlayNetworking.registerGlobalReceiver(DemandQuery.ID,(msg,ctx) -> request(ctx.player(),msg.placement()));
    }

    private static void request(ServerPlayerEntity player, UUID placement) {
        var server = player.getServerWorld().getServer();
        var ctx = Syncmatica.getContext(Syncmatica.SERVER_CONTEXT);
        if (ctx == null || !ctx.isStarted() || !ServerPlayNetworking.canSend(player,DemandPart.ID)) return;
        var p = ctx.getSyncmaticManager().getPlacement(placement);
        if (p == null || server.getTicks() < limit.getOrDefault(player.getUuid(),0)) return;
        limit.put(player.getUuid(), server.getTicks()+5);
        UUID hash = p.getHash();
        var cached = recent.get(hash);
        if (cached != null) {
            reply(player, hash, cached);
            return;
        }
        if (pending.size() >= 32 && !pending.containsKey(hash)) {
            reply(player, hash, new byte[0]);
            return;
        }
        var file = ctx.getLitematicFolder().resolve(hash + ".litematic");
        var dir = ctx.getConfigFolder().resolve("materials-v1");
        var future = pending.computeIfAbsent(hash, key -> CompletableFuture.supplyAsync(
            () -> load(file, dir, key),worker));
        future.whenCompleteAsync((bytes, error) -> {
            if (pending.remove(hash,future) && bytes != null && bytes.length > 0) {
                recent.put(hash,bytes);
                int used = recent.values().stream().mapToInt(v -> v.length).sum();
                while (recent.size()>64 || used>16*1024*1024) used -= recent.remove(recent.keySet().iterator().next()).length;
            }
            if (server.getPlayerManager().getPlayer(player.getUuid()) == player &&
                ctx.getSyncmaticManager().getPlacement(placement) == p) {
                reply(player,hash,bytes == null ? new byte[0] : bytes);
            }
        },server);
    }

    static byte[] load(Path source, Path dir, UUID hash) {
        Path index = dir.resolve(hash+".nbt");
        if (Files.isRegularFile(index)) {
            try {
                if (Files.size(index) <= DemandPart.LIMIT) {
                    byte[] bytes = Files.readAllBytes(index);
                    DemandIndex.decode(bytes);
                    return bytes;
                }
            } catch (Exception e) { Syncmatica.LOGGER.warn("Rebuilding material cache for {}",hash,e); }
        }
        try {
            byte[] bytes = DemandIndex.build(source);
            try {
                Files.createDirectories(dir);
                Path tmp = Files.createTempFile(dir,hash.toString(),".tmp");
                try {
                    Files.write(tmp,bytes);
                    Files.move(tmp,index,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
                } finally { Files.deleteIfExists(tmp); }
                Syncmatica.LOGGER.info("Stored material index for {}",hash);
            } catch (IOException e) { Syncmatica.LOGGER.warn("Cannot persist material index for {}",hash,e); }
            return bytes;
        } catch (Exception ex) {
            Syncmatica.LOGGER.warn("Using local Litematica conversion for {} ({})",hash,ex.getMessage());
            return new byte[0];
        }
    }

    private static void reply(ServerPlayerEntity player,UUID hash,byte[] bytes) {
        int parts = Math.max(1,(bytes.length + DemandPart.CHUNK-1)/DemandPart.CHUNK);
        for (int i=0; i<parts; i++) {
            int offset = i*DemandPart.CHUNK;
            ServerPlayNetworking.send(player,new DemandPart(hash,i,parts,
                Arrays.copyOfRange(bytes,offset,Math.min(bytes.length,offset+DemandPart.CHUNK))));
        }
    }
}
