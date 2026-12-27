package com.recapture.mixin;

import net.minecraft.client.gui.screens.advancements.AdvancementTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(AdvancementTab.class)
public interface AdvancementTabAccessor {
	@Accessor("scrollX")
	double recapture$scrollX();

	@Accessor("scrollY")
	double recapture$scrollY();

	@Accessor("scrollX")
	void recapture$setScrollX(double value);

	@Accessor("scrollY")
	void recapture$setScrollY(double value);

	@Accessor("centered")
	void recapture$setCentered(boolean value);
}
