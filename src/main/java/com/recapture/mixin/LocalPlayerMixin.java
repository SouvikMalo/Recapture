package com.recapture.mixin;

import com.recapture.recorder.PacketCapture;
import com.recapture.replay.ReplaySession;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.sounds.SoundEvent;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LocalPlayer.class)
public abstract class LocalPlayerMixin {
	/** The local player normally takes this from the keyboard, which replay does not have. */
	@Inject(method = "isCrouching", at = @At("HEAD"), cancellable = true)
	private void recapture$crouching(CallbackInfoReturnable<Boolean> cir) {
		ReplaySession session = ReplaySession.active();
		if (session != null && session.isWorld()) {
			cir.setReturnValue(session.crouching());
		}
	}

	/** Own footsteps and similar sounds never come from the server. */
	@Inject(method = "playSound", at = @At("HEAD"))
	private void recapture$sound(SoundEvent sound, float volume, float pitch, CallbackInfo ci) {
		LocalPlayer self = (LocalPlayer) (Object) this;
		PacketCapture.INSTANCE.sound(BuiltInRegistries.SOUND_EVENT.wrapAsHolder(sound), self.getSoundSource(),
				self.getX(), self.getY(), self.getZ(), volume, pitch, self.getRandom().nextLong());
	}
}
