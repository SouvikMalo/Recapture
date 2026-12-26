package com.recapture.mixin;

import net.minecraft.world.entity.WalkAnimationState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(WalkAnimationState.class)
public interface WalkAnimationAccessor {
	@Accessor("speedOld")
	void recapture$setSpeedOld(float value);

	@Accessor("speed")
	void recapture$setSpeed(float value);

	@Accessor("position")
	void recapture$setPosition(float value);
}
