package com.recapture.ui;

import com.recapture.mixin.AdvancementTabAccessor;
import com.recapture.mixin.AdvancementsScreenAccessor;
import com.recapture.mixin.ChatScreenAccessor;
import com.recapture.mixin.CreativeScreenAccessor;
import com.recapture.storage.UiState;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.advancements.AdvancementTab;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;

/** Reads typing, tabs and scrolling from a screen, and puts them back during replay. */
public final class ScreenStates {
	private ScreenStates() {
	}

	public static UiState read(Screen screen, int type, boolean debug, float mouseX, float mouseY) {
		String tab = "", text = "";
		int cursor = 0;
		double scrollX = 0, scrollY = 0;
		if (type == UiState.CHAT && screen instanceof ChatScreen) {
			EditBox input = ((ChatScreenAccessor) screen).recapture$input();
			text = input.getValue();
			cursor = input.getCursorPosition();
		} else if (type == UiState.INVENTORY && screen instanceof CreativeModeInventoryScreen) {
			CreativeScreenAccessor creative = (CreativeScreenAccessor) screen;
			tab = Integer.toString(CreativeModeTabs.allTabs().indexOf(CreativeScreenAccessor.recapture$selectedTab()));
			text = creative.recapture$searchBox().getValue();
			cursor = creative.recapture$searchBox().getCursorPosition();
			scrollY = creative.recapture$scroll();
		} else if (type == UiState.ADVANCEMENTS && screen instanceof AdvancementsScreen) {
			AdvancementsScreenAccessor advancements = (AdvancementsScreenAccessor) screen;
			AdvancementTab selected = advancements.recapture$selectedTab();
			for (var entry : advancements.recapture$tabs().entrySet()) {
				if (entry.getValue() == selected) {
					tab = entry.getKey().id().toString();
					scrollX = ((AdvancementTabAccessor) selected).recapture$scrollX();
					scrollY = ((AdvancementTabAccessor) selected).recapture$scrollY();
				}
			}
		}
		return new UiState(type, debug, mouseX, mouseY, tab, text, cursor, scrollX, scrollY);
	}

	static void apply(Screen screen, UiState state) {
		if (state.screen() == UiState.CHAT && screen instanceof ChatScreen) {
			type(((ChatScreenAccessor) screen).recapture$input(), state);
		} else if (state.screen() == UiState.INVENTORY && screen instanceof CreativeModeInventoryScreen inventory) {
			CreativeScreenAccessor creative = (CreativeScreenAccessor) screen;
			if (!state.tab().isEmpty()) {
				int index = Integer.parseInt(state.tab());
				if (index >= 0 && index < CreativeModeTabs.allTabs().size()) {
					CreativeModeTab wanted = CreativeModeTabs.allTabs().get(index);
					if (wanted != CreativeScreenAccessor.recapture$selectedTab()) {
						creative.recapture$selectTab(wanted);
					}
				}
			}
			EditBox search = creative.recapture$searchBox();
			if (!search.getValue().equals(state.text())) {
				type(search, state);
				creative.recapture$refreshSearch();
			}
			creative.recapture$setScroll((float) state.scrollY());
			inventory.getMenu().scrollTo((float) state.scrollY());
		} else if (state.screen() == UiState.ADVANCEMENTS && screen instanceof AdvancementsScreen advancements) {
			AdvancementsScreenAccessor access = (AdvancementsScreenAccessor) screen;
			for (var entry : access.recapture$tabs().entrySet()) {
				if (entry.getKey().id().toString().equals(state.tab())) {
					if (access.recapture$selectedTab() != entry.getValue()) {
						advancements.onSelectedTabChanged(entry.getKey());
					}
					AdvancementTabAccessor tab = (AdvancementTabAccessor) entry.getValue();
					tab.recapture$setCentered(true);
					tab.recapture$setScrollX(state.scrollX());
					tab.recapture$setScrollY(state.scrollY());
				}
			}
		}
	}

	private static void type(EditBox box, UiState state) {
		if (!box.getValue().equals(state.text())) {
			box.setValue(state.text());
		}
		box.moveCursorTo(state.cursor(), false);
	}
}
