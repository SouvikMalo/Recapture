package com.recapture.mixin;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(CreativeModeInventoryScreen.class)
public interface CreativeScreenAccessor {
	@Accessor("selectedTab")
	static CreativeModeTab recapture$selectedTab() {
		throw new AssertionError();
	}

	@Accessor("searchBox")
	EditBox recapture$searchBox();

	@Accessor("scrollOffs")
	float recapture$scroll();

	@Accessor("scrollOffs")
	void recapture$setScroll(float value);

	@Invoker("selectTab")
	void recapture$selectTab(CreativeModeTab tab);

	@Invoker("refreshSearchResults")
	void recapture$refreshSearch();
}
