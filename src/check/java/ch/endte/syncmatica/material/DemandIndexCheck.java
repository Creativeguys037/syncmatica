package ch.endte.syncmatica.material;

import net.minecraft.nbt.*;
import java.io.IOException;
import java.util.Arrays;

/** No game client required. The 22nd three-bit entry crosses a long boundary. */
public final class DemandIndexCheck {
    public static void main(String[] args) throws IOException {
        var region = new NbtCompound();
        var size = new NbtCompound();
        size.putInt("x",-75);
        size.putInt("y",1);
        size.putInt("z",1);
        region.put("Size",size);
        var palette = new NbtList();
        for (int i=0; i<7; ++i) {
            var state = new NbtCompound();
            state.putString("Name","test:state"+i);
            palette.add(state);
        }
        region.put("BlockStatePalette",palette);
        var packed = new java.math.BigInteger("0");
        for (int i=0; i<75; ++i) {
            int id = i==74 ? 6 : i%5+1;
            packed = packed.or(java.math.BigInteger.valueOf(id).shiftLeft(3*i));
        }
        long[] words = new long[4];
        for (int i=0; i<words.length; ++i) words[i]=packed.shiftRight(64*i).longValue();
        region.putLongArray("BlockStates",words);
        var tiles = new NbtList();
        var chest = new NbtCompound();
        var items = new NbtList();
        for (int i=1; i<=2; i++) {
            var item = new NbtCompound();
            item.putString("id","minecraft:stone");
            item.putByte("Slot",(byte)i);
            item.putInt("count",i);
            items.add(item);
        }
        chest.put("Items",items);
        chest.putInt("x",74);
        chest.putString("CustomName","\"Box\"");
        tiles.add(chest);
        region.put("TileEntities",tiles);
        var result = DemandIndex.countRegion(region);
        if (!Arrays.equals(result.getIntArray("Counts"),new int[]{0,15,15,15,15,14,1})) throw new AssertionError("states");
        if (result.getList("Items",10).getCompound(0).getLong("Total")!=3) throw new AssertionError("item totals");
        if (result.getList("Named",10).getCompound(0).getInt("Slot")!=6) throw new AssertionError("named block");
        region.putLongArray("BlockStates",new long[1]);
        try {
            DemandIndex.countRegion(region);
            throw new AssertionError("truncated input should be rejected");
        } catch (IOException expected) {
            System.out.println("Material index checks passed");
        }
    }
}
