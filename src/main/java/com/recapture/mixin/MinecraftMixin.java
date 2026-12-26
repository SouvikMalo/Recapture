package com.recapture.mixin;

import com.recapture.ui.ReplayScreen;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Keeps the replay controls in charge when recorded packets open or close a screen. */
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
	@Inject(method = "setScreen", at = @At("HEAD"), cancellable = true)
	private void recapture$keepControls(Screen next, CallbackInfo ci) {
		if (((Minecraft) (Object) this).screen instanceof ReplayScreen controls && controls.intercept(next)) {
			ci.cancel();
		}
	}
}
