package ch.endte.syncmatica.material;

import net.minecraft.item.ItemStack;
import net.minecraft.network.RegistryByteBuf;
import net.minecraft.network.codec.PacketCodec;
import net.minecraft.network.packet.CustomPayload;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import java.util.*;

public final class MaterialPackets {
    public enum Action { READ, ADD, REMOVE }

    /** Separate channel keeps the former read-on-demand protocol usable for older clients. */
    public record Watch(UUID placement, boolean open) implements CustomPayload {
        public static final Id<Watch> ID = new Id<>(Identifier.of("syncmatica_materials","watch_v3"));
        public static final PacketCodec<RegistryByteBuf,Watch> CODEC = PacketCodec.of(
            (msg,b) -> { b.writeUuid(msg.placement); b.writeBoolean(msg.open); },
            b -> new Watch(b.readUuid(), b.readBoolean()));
        public Id<Watch> getId() { return ID; }
    }

    public record Request(Action action, UUID placement, Identifier dimension, BlockPos pos) implements CustomPayload {
        public static final Id<Request> ID = new Id<>(Identifier.of("syncmatica_materials","supply_request_v1"));
        public static final PacketCodec<RegistryByteBuf,Request> CODEC = PacketCodec.of(Request::write,
            b -> new Request(b.readEnumConstant(Action.class), b.readUuid(), b.readIdentifier(), b.readBlockPos()));
        private void write(RegistryByteBuf b) {
            b.writeEnumConstant(action);
            b.writeUuid(placement);
            b.writeIdentifier(dimension);
            b.writeBlockPos(pos);
        }
        public Id<Request> getId() { return ID; }
    }

    public record DemandQuery(UUID placement) implements CustomPayload {
        public static final Id<DemandQuery> ID = new Id<>(Identifier.of("syncmatica_materials","demand_request_v2"));
        public static final PacketCodec<RegistryByteBuf,DemandQuery> CODEC = PacketCodec.of(
            (msg,b) -> b.writeUuid(msg.placement), b -> new DemandQuery(b.readUuid()));
        public Id<DemandQuery> getId() { return ID; }
    }

    public record DemandPart(UUID hash, int index, int parts, byte[] bytes) implements CustomPayload {
        public static final int CHUNK = 128 * 1024, LIMIT = 64 * CHUNK;
        public static final Id<DemandPart> ID = new Id<>(Identifier.of("syncmatica_materials","demand_part_v2"));
        public static final PacketCodec<RegistryByteBuf,DemandPart> CODEC = PacketCodec.of((msg,b) -> {
            b.writeUuid(msg.hash);
            b.writeVarInt(msg.index);
            b.writeVarInt(msg.parts);
            b.writeByteArray(msg.bytes);
        }, b -> new DemandPart(b.readUuid(), b.readVarInt(), b.readVarInt(), b.readByteArray(CHUNK)));
        public Id<DemandPart> getId() { return ID; }
    }

    public record Marker(UUID placement, Identifier dimension, BlockPos pos, String player, boolean loaded, boolean counted) {}

    public record Markers(List<Marker> entries) implements CustomPayload {
        public static final Id<Markers> ID = new Id<>(Identifier.of("syncmatica_materials","supply_markers_v2"));
        public static final PacketCodec<RegistryByteBuf,Markers> CODEC = PacketCodec.of(Markers::write, Markers::read);
        private static Markers read(RegistryByteBuf b) {
            int n = b.readVarInt();
            if (n < 0 || n > 512) throw new IllegalArgumentException("marker count");
            List<Marker> entries = new ArrayList<>();
            for (int i=0; i<n; i++) entries.add(new Marker(b.readUuid(), b.readIdentifier(), b.readBlockPos(),
                b.readString(64), b.readBoolean(), b.readBoolean()));
            return new Markers(List.copyOf(entries));
        }
        private void write(RegistryByteBuf b) {
            b.writeVarInt(entries.size());
            for (var mark : entries) {
                b.writeUuid(mark.placement);
                b.writeIdentifier(mark.dimension);
                b.writeBlockPos(mark.pos);
                b.writeString(mark.player, 64);
                b.writeBoolean(mark.loaded);
                b.writeBoolean(mark.counted);
            }
        }
        public Id<Markers> getId() { return ID; }
    }

    public record Quantity(ItemStack stack, long count) {}
    public record Stock(UUID placement, boolean first, boolean last, boolean incomplete, List<Quantity> items)
        implements CustomPayload {
        public static final Id<Stock> ID = new Id<>(Identifier.of("syncmatica_materials","supply_counts_v1"));
        public static final PacketCodec<RegistryByteBuf,Stock> CODEC = PacketCodec.of(Stock::write, Stock::read);
        private static Stock read(RegistryByteBuf b) {
            var id = b.readUuid();
            boolean first = b.readBoolean(), last = b.readBoolean(), incomplete = b.readBoolean();
            int size = b.readVarInt();
            if (size < 0 || size > 32) throw new IllegalArgumentException("stock count");
            List<Quantity> items = new ArrayList<>();
            for (int i=0; i<size; i++) items.add(new Quantity(ItemStack.PACKET_CODEC.decode(b), b.readVarLong()));
            return new Stock(id, first, last, incomplete, items);
        }
        private void write(RegistryByteBuf b) {
            b.writeUuid(placement);
            b.writeBoolean(first);
            b.writeBoolean(last);
            b.writeBoolean(incomplete);
            b.writeVarInt(items.size());
            for (var q : items) {
                ItemStack.PACKET_CODEC.encode(b, q.stack);
                b.writeVarLong(q.count);
            }
        }
        public Id<Stock> getId() { return ID; }
    }
}
