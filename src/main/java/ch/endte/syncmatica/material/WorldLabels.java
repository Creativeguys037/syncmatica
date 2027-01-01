package ch.endte.syncmatica.material;

import ch.endte.syncmatica.material.MaterialPackets.Marker;
import ch.endte.syncmatica.material.MaterialPackets.Markers;
import java.util.*;
import net.minecraft.entity.EntityType;
import net.minecraft.entity.decoration.DisplayEntity;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.network.packet.s2c.play.*;
import net.minecraft.server.network.ServerPlayerEntity;
import net.minecraft.server.world.ServerWorld;
import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Vec3d;

/** Clients without the overlay channel see vanilla text displays. Only packets, no ticking/saved entities. */
final class WorldLabels {
    private final Map<BlockPos,Integer> shown = new HashMap<>();
    private Markers last;
    private UUID playerId;
    private int entityId;
    private ServerWorld dimension;
    private BlockPos origin;

    private static final class Label extends DisplayEntity.TextDisplayEntity {
        Label(ServerWorld world) {
            super(EntityType.TEXT_DISPLAY,world);
            var config = new NbtCompound();
            config.putString("text","{\"text\":\"◆ 共享材料\",\"color\":\"aqua\"}");
            config.putString("billboard","center");
            config.putString("alignment","center");
            config.putInt("background",0x80082029);
            readCustomDataFromNbt(config);
        }
    }

    void clear(ServerPlayerEntity player) {
        if (!shown.isEmpty()) {
            player.networkHandler.sendPacket(new EntitiesDestroyS2CPacket(shown.values().stream().mapToInt(Integer::intValue).toArray()));
            shown.clear();
        }
        last = null;
    }

    void update(ServerPlayerEntity player, Markers snapshot) {
        var world = player.getServerWorld();
        var pos = player.getBlockPos();
        if (world != dimension || !player.getUuid().equals(playerId) || entityId != player.getId()) {
            clear(player);
            dimension = world;
            playerId = player.getUuid();
            entityId = player.getId();
        }
        if (last == snapshot && pos.equals(origin)) return;
        origin = pos;
        last = snapshot;
        var visible = new HashSet<BlockPos>();
        for (Marker marker : snapshot.entries()) {
            var block = marker.pos();
            if (!marker.loaded() || !marker.dimension().equals(world.getRegistryKey().getValue())
                || !block.isWithinDistance(pos,48) || !visible.add(block) || shown.containsKey(block)) continue;
            var label = new Label(world);
            var data = label.getDataTracker().getChangedEntries();
            if (data == null) continue;
            shown.put(block,label.getId());
            player.networkHandler.sendPacket(new EntitySpawnS2CPacket(label.getId(),label.getUuid(),
                block.getX()+0.5,block.getY()+1.08,block.getZ()+0.5,0,0,EntityType.TEXT_DISPLAY,0,Vec3d.ZERO,0));
            player.networkHandler.sendPacket(new EntityTrackerUpdateS2CPacket(label.getId(),data));
        }
        shown.entrySet().removeIf(entry -> {
            if (visible.contains(entry.getKey())) return false;
            player.networkHandler.sendPacket(new EntitiesDestroyS2CPacket(entry.getValue()));
            return true;
        });
    }
}
