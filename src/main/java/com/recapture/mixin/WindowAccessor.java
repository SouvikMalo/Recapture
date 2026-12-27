package com.recapture.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(Window.class)
public interface WindowAccessor {
	@Accessor("framebufferWidth")
	void recapture$setFramebufferWidth(int width);

	@Accessor("framebufferHeight")
	void recapture$setFramebufferHeight(int height);
}
