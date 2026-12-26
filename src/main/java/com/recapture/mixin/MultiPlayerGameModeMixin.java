package com.recapture.mixin;

import com.recapture.recorder.PacketCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** The server does not tell a player about their own block breaking, so record it here. */
@Mixin(MultiPlayerGameMode.class)
public abstract class MultiPlayerGameModeMixin {
	@Unique
	private BlockState recapture$breaking;

	@Inject(method = "destroyBlock", at = @At("HEAD"))
	private void recapture$before(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		Minecraft client = Minecraft.getInstance();
		recapture$breaking = client.level == null ? null : client.level.getBlockState(pos);
	}

	@Inject(method = "destroyBlock", at = @At("RETURN"))
	private void recapture$after(BlockPos pos, CallbackInfoReturnable<Boolean> cir) {
		if (cir.getReturnValueZ() && recapture$breaking != null) {
			PacketCapture.INSTANCE.blockBroken(Minecraft.getInstance(), pos, recapture$breaking);
		}
	}
}
