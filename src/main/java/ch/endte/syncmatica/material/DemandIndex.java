package ch.endte.syncmatica.material;

import net.minecraft.nbt.*;
import java.io.*;
import java.nio.file.*;
import java.util.*;
import static ch.endte.syncmatica.material.MaterialPackets.DemandPart;

/** File-only, off the tick thread. Keep region boundaries for local subregion toggles. */
public final class DemandIndex {
    private static final int MAX_INDEX = 64 * 1024 * 1024;

    public static NbtCompound decode(byte[] bytes) throws IOException {
        var root = NbtIo.readCompressed(new ByteArrayInputStream(bytes), NbtSizeTracker.of(MAX_INDEX));
        if (root.getInt("Format") != 1 || !root.contains("Regions", NbtElement.COMPOUND_TYPE))
            throw new IOException("Unknown material index");
        return root.getCompound("Regions");
    }

    static byte[] build(Path source) throws IOException {
        var data = NbtIo.readCompressed(source, NbtSizeTracker.of(256L * 1024 * 1024));
        var regions = data.getCompound("Regions");
        if (regions.isEmpty() || data.getInt("Version") < 5 || data.getInt("Version") > 7
            || data.getInt("MinecraftDataVersion") < 3837) throw new IOException("Requires Litematica data conversion");
        var root = new NbtCompound();
        var summary = new NbtCompound();
        root.putInt("Format",1);
        root.put("Regions",summary);
        for (String name : regions.getKeys()) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            summary.put(name, countRegion(regions.getCompound(name)));
        }
        var output = new ByteArrayOutputStream();
        NbtIo.writeCompressed(root, output);
        if (output.size() > DemandPart.LIMIT) throw new IOException("Material index too large");
        byte[] bytes = output.toByteArray();
        decode(bytes);
        return bytes;
    }

    static NbtCompound countRegion(NbtCompound region) throws IOException {
        var size = region.getCompound("Size");
        int x = Math.absExact(size.getInt("x")), y = Math.absExact(size.getInt("y")), z = Math.absExact(size.getInt("z"));
        int volume = Math.multiplyExact(Math.multiplyExact(x, y), z);
        var palette = region.getList("BlockStatePalette", NbtElement.COMPOUND_TYPE);
        long[] packed = region.getLongArray("BlockStates");
        int bits = Math.max(2, Integer.SIZE - Integer.numberOfLeadingZeros(palette.size() - 1));
        if (palette.isEmpty() || volume == 0 || (long)packed.length * 64 < (long)volume * bits)
            throw new IOException("Incomplete block data");
        int[] counts = new int[palette.size()];
        for (int i=0; i<volume; i++) {
            if ((i & 0xfffff) == 0 && Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int slot = read(packed, bits, i);
            if (slot >= counts.length) throw new IOException("Invalid palette index");
            counts[slot]++;
        }
        var result = new NbtCompound();
        var names = new NbtList();
        Map<NbtCompound,Long> items = new LinkedHashMap<>();
        for (var entry : region.getList("TileEntities",NbtElement.COMPOUND_TYPE)) {
            var tile = (NbtCompound)entry;
            if (tile.contains("CustomName", NbtElement.STRING_TYPE)) {
                int a = tile.getInt("x"), b = tile.getInt("y"), c = tile.getInt("z");
                if (a >= 0 && a < x && b >= 0 && b < y && c >= 0 && c < z) {
                    var named = new NbtCompound();
                    named.putInt("Slot", read(packed, bits, (b*z+c)*x+a));
                    named.putString("Name",tile.getString("CustomName"));
                    names.add(named);
                }
            }
            for (var item : tile.getList("Items",NbtElement.COMPOUND_TYPE)) add(items, (NbtCompound)item);
            for (String field : List.of("Item","RecordItem","Book","book","item")) {
                if (tile.contains(field, NbtElement.COMPOUND_TYPE)) add(items, tile.getCompound(field));
            }
        }
        var rows = new NbtList();
        items.forEach((icon, amount) -> {
            var row = new NbtCompound();
            row.put("Item",icon);
            row.putLong("Total",amount);
            rows.add(row);
        });
        result.put("Items",rows);
        result.put("Named",names);
        result.put("Palette",palette);
        result.putIntArray("Counts",counts);
        return result;
    }

    private static void add(Map<NbtCompound,Long> items, NbtCompound stack) {
        if (stack.isEmpty()) return;
        var copy = stack.copy();
        copy.remove("Slot");
        int n = copy.contains("count") ? copy.getInt("count") : 1;
        copy.putInt("count",1);
        if (n > 0) items.merge(copy,(long)n, Math::addExact);
    }

    // Litematic arrays are tightly packed. An entry can cross a 64-bit boundary.
    private static int read(long[] array, int bits, int i) {
        long start = (long)bits*i;
        int word = (int)(start >>> 6), shift = (int)(start & 63);
        long value = array[word] >>> shift;
        if (shift+bits > 64) value |= array[word+1] << (64-shift);
        return (int)(value & ((1L << bits)-1));
    }
}
