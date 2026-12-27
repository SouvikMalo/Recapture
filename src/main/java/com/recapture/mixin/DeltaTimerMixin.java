package com.recapture.mixin;

import com.recapture.export.VideoExport;
import net.minecraft.client.DeltaTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

/** During export, game time moves by exactly one video frame at a time. */
@Mixin(DeltaTracker.Timer.class)
public abstract class DeltaTimerMixin {
	@ModifyVariable(method = "advanceTime", at = @At("HEAD"), argsOnly = true)
	private long recapture$videoTime(long millis) {
		return VideoExport.gameMillis(millis);
	}
}
