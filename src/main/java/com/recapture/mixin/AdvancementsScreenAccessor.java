package com.recapture.mixin;

import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.client.gui.screens.advancements.AdvancementTab;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

@Mixin(AdvancementsScreen.class)
public interface AdvancementsScreenAccessor {
	@Accessor("selectedTab")
	AdvancementTab recapture$selectedTab();

	@Accessor("tabs")
	Map<AdvancementHolder, AdvancementTab> recapture$tabs();
}
