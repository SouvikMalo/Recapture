package com.recapture.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import com.recapture.ReCapture;
import com.recapture.export.VideoExport;
import com.recapture.replay.ReplaySession;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Priority above the default so that this sees the FOV after zoom mods changed it. */
@Mixin(value = GameRenderer.class, priority = 2000)
public abstract class GameRendererMixin {
	@Inject(method = "render", at = @At("TAIL"))
	private void recapture$capture(CallbackInfo ci) {
		if (VideoExport.active() != null) {
			VideoExport.active().frameDrawn(Minecraft.getInstance());
		}
	}

	@ModifyReturnValue(method = "getFov", at = @At("RETURN"))
	private float recapture$fov(float fov, @Local(argsOnly = true) Camera camera,
			@Local(argsOnly = true) boolean useFovSetting) {
		if (!useFovSetting) {
			return fov; // the separate FOV used for the hand
		}
		ReplaySession session = ReplaySession.active();
		if (session != null) {
			return session.fov();
		}
		Minecraft client = Minecraft.getInstance();
		if (ReCapture.recorder() != null && ReCapture.recorder().isRecording() && client.level != null) {
			Vec3 position = camera.position();
			Vector3f look = camera.rotation().transform(new Vector3f(0, 0, -1));
			float yaw = (float) Math.toDegrees(Math.atan2(-look.x, look.z));
			float pitch = (float) -Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, look.y))));
			ReCapture.recorder().frame(client.level.dimension().identifier().toString(),
					position.x, position.y, position.z, yaw, pitch, fov);
		}
		return fov;
	}
}
