package ch.endte.syncmatica.mixin;

import ch.endte.syncmatica.material.client.BuildProgress;
import net.minecraft.block.BlockState;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.chunk.WorldChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(WorldChunk.class)
abstract class MixinMaterialChunk {
    @Inject(method="setBlockState",at=@At("RETURN"))
    private void syncmatica$changed(BlockPos pos, BlockState state, boolean moved, CallbackInfoReturnable<BlockState> result) {
        WorldChunk chunk = (WorldChunk)(Object)this;
        if (chunk.getWorld().isClient && result.getReturnValue()!=null && result.getReturnValue()!=state)
            BuildProgress.edited(chunk.getWorld(),chunk.getPos().toLong(),pos,result.getReturnValue(),state);
    }
}
