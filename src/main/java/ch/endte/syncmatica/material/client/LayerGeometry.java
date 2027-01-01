package ch.endte.syncmatica.material.client;

import net.minecraft.util.math.BlockPos;
import net.minecraft.util.math.Direction;

/** Local storage coordinates increase from the minimum corner, even for negative region sizes. */
record LayerGeometry(BlockPos base, BlockPos dx, BlockPos dz, int width, int height, int depth) {
    record Bounds(int x0,int y0,int z0,int x1,int y1,int z1) {
        boolean empty() { return x0>x1 || y0>y1 || z0>z1; }
        boolean contains(BlockPos pos) {
            return pos.getX()>=x0 && pos.getX()<=x1 && pos.getY()>=y0 && pos.getY()<=y1
                && pos.getZ()>=z0 && pos.getZ()<=z1;
        }
        Bounds clip(Direction.Axis axis,int lo,int hi) {
            return switch(axis) {
                case X -> new Bounds(Math.max(x0,lo),y0,z0,Math.min(x1,hi),y1,z1);
                case Y -> new Bounds(x0,Math.max(y0,lo),z0,x1,Math.min(y1,hi),z1);
                case Z -> new Bounds(x0,y0,Math.max(z0,lo),x1,y1,Math.min(z1,hi));
            };
        }
    }

    static LayerGeometry of(BlockPos anchor, BlockPos size, BlockPos dx, BlockPos dz) {
        int x = Math.min(0,size.getX()+1), y = Math.min(0,size.getY()+1), z = Math.min(0,size.getZ()+1);
        BlockPos start = anchor.add(x*dx.getX()+z*dz.getX(),y,x*dx.getZ()+z*dz.getZ());
        return new LayerGeometry(start,dx,dz,Math.abs(size.getX()),Math.abs(size.getY()),Math.abs(size.getZ()));
    }

    Bounds bounds() {
        int x = base.getX(), y = base.getY(), z = base.getZ();
        int endX = x+(width-1)*dx.getX()+(depth-1)*dz.getX();
        int endZ = z+(width-1)*dx.getZ()+(depth-1)*dz.getZ();
        return new Bounds(Math.min(x,endX),y,Math.min(z,endZ),Math.max(x,endX),y+height-1,Math.max(z,endZ));
    }

    BlockPos.Mutable local(int x, int y, int z, BlockPos.Mutable out) {
        x -= base.getX();
        z -= base.getZ();
        return out.set(x*dx.getX()+z*dx.getZ(),y-base.getY(),x*dz.getX()+z*dz.getZ());
    }
}
