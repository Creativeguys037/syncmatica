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
}
