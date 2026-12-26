package com.recapture.mixin;

import com.recapture.replay.ReplaySession;
import com.recapture.storage.CameraSample;
import net.minecraft.client.Camera;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** During replay, replaces the camera after the game has set it up. */
@Mixin(Camera.class)
public abstract class CameraMixin {
	@Shadow
	protected abstract void setRotation(float yaw, float pitch);

	@Shadow
	protected abstract void setPosition(double x, double y, double z);

	@Inject(method = "setup", at = @At("TAIL"))
	private void recapture$replayCamera(Level level, Entity entity, boolean detached, boolean mirrored,
			float partialTick, CallbackInfo ci) {
		ReplaySession session = ReplaySession.active();
		if (session != null) {
			CameraSample sample = session.frame(partialTick);
			setRotation(sample.yaw(), sample.pitch());
			setPosition(sample.x(), sample.y(), sample.z());
		}
	}
}
