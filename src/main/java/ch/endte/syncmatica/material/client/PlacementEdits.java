package ch.endte.syncmatica.material.client;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import java.util.function.Function;

/** First state before each edit, compared with the final world state when viewing the list. */
final class PlacementEdits {
    enum Result { UNCHANGED, CHANGED, RESCAN }
    static final int MAX_EDITS = 128;
    private final Long2ObjectOpenHashMap<BlockState> originals = new Long2ObjectOpenHashMap<>(4);

    boolean record(long pos, BlockState before) {
        if (originals.size() >= MAX_EDITS && !originals.containsKey(pos)) return false;
        originals.putIfAbsent(pos,before);
        return true;
    }

    int size() { return originals.size(); }

    Result apply(Object2IntOpenHashMap<BlockState> counts, Function<BlockPos,BlockState> planned,
                 Function<BlockPos,BlockState> actual, BlockPos.Mutable cursor) {
        Object2IntOpenHashMap<BlockState> delta = null;
        var it = originals.long2ObjectEntrySet().fastIterator();
        while (it.hasNext()) {
            var entry = it.next();
            cursor.set(entry.getLongKey());
            var expected = planned.apply(cursor);
            if (expected.isAir()) continue;
            // Named blocks and their NBT need the normal full check.
            if (expected.hasBlockEntity()) return Result.RESCAN;
            var before = BuildProgress.credit(expected,entry.getValue());
            var after = BuildProgress.credit(expected,actual.apply(cursor));
            if (before==after) continue;
            if (delta==null) delta=new Object2IntOpenHashMap<>(4);
            if (before!=null) delta.addTo(before,-1);
            if (after!=null) delta.addTo(after,1);
        }
        if (delta==null) return Result.UNCHANGED;
        boolean altered = false;
        for (var change : delta.object2IntEntrySet()) {
            if (change.getIntValue()==0) continue;
            if (counts.getInt(change.getKey())+change.getIntValue()<0) return Result.RESCAN;
            altered = true;
        }
        if (!altered) return Result.UNCHANGED;
        for (var change : delta.object2IntEntrySet()) {
            var state = change.getKey();
            int n = counts.getInt(state)+change.getIntValue();
            if (n==0) counts.removeInt(state);
            else counts.put(state,n);
        }
        return Result.CHANGED;
    }
}
