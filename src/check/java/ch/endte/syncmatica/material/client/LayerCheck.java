package ch.endte.syncmatica.material.client;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;
import net.minecraft.SharedConstants;
import net.minecraft.Bootstrap;
import net.minecraft.block.Blocks;
import net.minecraft.block.enums.SlabType;
import net.minecraft.state.property.Properties;
import net.minecraft.item.*;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.text.Text;
import net.minecraft.inventory.SimpleInventory;
import ch.endte.syncmatica.material.InventoryMirror;

public final class LayerCheck {
    private static void check(boolean value) { if (!value) throw new AssertionError(); }

    public static void main(String[] args) {
        var anchor = new BlockPos(-17,32,15);
        int cases = 0;
        for (int a : new int[]{-1,1}) for (int b : new int[]{-1,1}) for (int c : new int[]{-1,1})
        for (int i : new int[]{-1,1}) for (int j : new int[]{-1,1}) for (boolean swap : new boolean[]{false,true}) {
            var dx = swap ? new BlockPos(0,0,i) : new BlockPos(i,0,0);
            var dz = swap ? new BlockPos(j,0,0) : new BlockPos(0,0,j);
            var g = LayerGeometry.of(anchor,new BlockPos(3*a,4*b,5*c),dx,dz);
            var r = g.bounds();
            var pos = new BlockPos.Mutable();
            for (int x=0;x<3;x++) for (int y=0;y<4;y++) for (int z=0;z<5;z++) {
                var p = anchor.add(dx.multiply(a*x)).add(0,b*y,0).add(dz.multiply(c*z));
                check(g.local(p.getX(),p.getY(),p.getZ(),pos).equals(new BlockPos(a<0?2-x:x,b<0?3-y:y,c<0?4-z:z)));
                check(!r.clip(Direction.Axis.X,p.getX(),p.getX()).empty());
                check(!r.clip(Direction.Axis.Y,p.getY(),p.getY()).empty());
                check(!r.clip(Direction.Axis.Z,p.getZ(),p.getZ()).empty());
                cases++;
            }
            check(r.clip(Direction.Axis.Y,37,40).empty());
            check(r.clip(Direction.Axis.X,r.x0()+1,r.x1()-1).x0()==r.x0()+1);
        }
        System.out.println("Passed "+cases+" transformed positions and layer bounds");
        SharedConstants.createGameVersion();
        Bootstrap.initialize();
        incrementalChecks();
        var slab = Blocks.STONE_SLAB.getDefaultState();
        var both = slab.with(Properties.SLAB_TYPE,SlabType.DOUBLE);
        check(BuildProgress.credit(both,slab)==slab);
        check(BuildProgress.credit(slab,both)==slab);
        check(BuildProgress.credit(slab,Blocks.DIRT.getDefaultState())==null);
        var candle = Blocks.CANDLE.getDefaultState();
        check(BuildProgress.credit(candle.with(Properties.CANDLES,4),candle)==candle);
        var tool = new ItemStack(Items.DIAMOND_PICKAXE);
        tool.set(DataComponentTypes.CUSTOM_NAME,Text.literal("Test"));
        check(MaterialFilter.NAMED.test(tool) && MaterialFilter.EQUIPMENT.test(tool));
        check(!MaterialFilter.ENCHANTED.test(tool));
        check(MaterialFilter.REDSTONE.test(new ItemStack(Items.REPEATER)));
        var hopper = new ItemStack(Items.HOPPER);
        check(MaterialFilter.BLOCK.test(hopper) && MaterialFilter.CONTAINER.test(hopper) && MaterialFilter.REDSTONE.test(hopper));
        var bag = new SimpleInventory(hopper);
        var mirror = new InventoryMirror();
        check(mirror.changed(bag) && !mirror.changed(bag));
        hopper.increment(1);
        check(mirror.changed(bag));
        System.out.println("Material credit, inventory change and filters passed");
    }

    private static void incrementalChecks() {
        var air = Blocks.AIR.getDefaultState();
        var stone = Blocks.STONE.getDefaultState();
        var slab = Blocks.STONE_SLAB.getDefaultState();
        var both = slab.with(Properties.SLAB_TYPE,SlabType.DOUBLE);
        var dirt = Blocks.DIRT.getDefaultState();
        var cursor = new BlockPos.Mutable();
        var one = new PlacementEdits();
        var counts = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<net.minecraft.block.BlockState>();
        check(one.record(new BlockPos(-17,-39,45).asLong(),air));
        check(one.record(new BlockPos(-17,-39,45).asLong(),stone));
        check(one.size()==1);
        check(one.apply(counts,p->stone,p->air,cursor)==PlacementEdits.Result.UNCHANGED);
        check(one.apply(counts,p->Blocks.CHEST.getDefaultState(),p->stone,cursor)==PlacementEdits.Result.RESCAN);
        check(one.apply(counts,p->stone,p->stone,cursor)==PlacementEdits.Result.CHANGED);
        check(counts.getInt(stone)==1);
        var overflow = new PlacementEdits();
        for (int i=0;i<PlacementEdits.MAX_EDITS;i++) check(overflow.record(i,air));
        check(!overflow.record(1024,stone));
        check(overflow.record(1,stone));
        counts.clear();
        var geometry = new LayerGeometry.Bounds(-16,-64,0,-1,63,15);
        check(geometry.contains(new BlockPos(-1,63,15)));
        check(!geometry.contains(new BlockPos(-1,64,15)));
        var options = new net.minecraft.block.BlockState[] { air, dirt, stone, slab, both };
        var actual = new net.minecraft.block.BlockState[16*128*16];
        var expected = actual.clone();
        var random = new java.util.Random(713);
        for (int j=0;j<actual.length;j++) {
            expected[j]=options[random.nextInt(options.length)];
            actual[j]=air;
        }
        java.util.function.ToIntFunction<BlockPos> idx = p -> (p.getY()+64)*256 + p.getZ()*16 + p.getX()+16;
        int[] reads = {0};
        int rounds=256;
        var reference = new it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap<net.minecraft.block.BlockState>();
        for (int r=0;r<rounds;r++) {
            var edits = new PlacementEdits();
            for (int i=0;i<8;i++) {
                int j = random.nextInt(actual.length);
                long pos = BlockPos.asLong((j&15)-16,(j>>8)-64,(j>>4)&15);
                check(edits.record(pos,actual[j]));
                actual[j]=options[random.nextInt(options.length)];
                check(edits.record(pos,actual[j]));
                actual[j]=options[random.nextInt(options.length)];
            }
            check(edits.apply(counts, p -> { reads[0]++; return expected[idx.applyAsInt(p)]; },
                p -> actual[idx.applyAsInt(p)],cursor)!=PlacementEdits.Result.RESCAN);
            reference.clear();
            for (int j=0;j<actual.length;j++) {
                if (expected[j].isAir()) continue;
                var credited=BuildProgress.credit(expected[j],actual[j]);
                if (credited!=null) reference.addTo(credited,1);
            }
            check(reference.equals(counts));
        }
        check(reads[0]<=rounds*8);
        System.out.println("Sparse edits matched full counts in "+rounds+" rounds. Positions read: "+reads[0]+" versus "+rounds*actual.length);
    }
}
