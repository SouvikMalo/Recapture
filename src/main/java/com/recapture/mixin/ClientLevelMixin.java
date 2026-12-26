package com.recapture.mixin;

import com.recapture.recorder.PacketCapture;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Holder;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Sounds caused by this player (placing blocks and so on) are played locally only. */
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
	@Inject(method = "playSeededSound(Lnet/minecraft/world/entity/Entity;DDDLnet/minecraft/core/Holder;Lnet/minecraft/sounds/SoundSource;FFJ)V",
			at = @At("HEAD"))
	private void recapture$sound(Entity cause, double x, double y, double z, Holder<SoundEvent> sound,
			SoundSource source, float volume, float pitch, long seed, CallbackInfo ci) {
		if (cause != null && cause == Minecraft.getInstance().player) {
			PacketCapture.INSTANCE.sound(sound, source, x, y, z, volume, pitch, seed);
		}
	}
}
