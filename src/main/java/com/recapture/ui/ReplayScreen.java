package com.recapture.ui;

import com.recapture.replay.ReplaySession;
import com.recapture.storage.UiState;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractSliderButton;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.util.Locale;

/** Playback controls drawn over the world. Closing it ends the replay. */
public final class ReplayScreen extends Screen {
	private Button play;
	private Button speed;
	private Timeline timeline;
	private boolean hidden;
	private String warning = "";
	private Screen recorded; // the screen the player had open, drawn but never given input
	private int recordedAge;
	private boolean recordedConfirmed;
	private boolean leaving;
	private boolean exporting;

	private final Runnable quit; // non-null for world playback

	public ReplayScreen() {
		this(null);
	}

	public ReplayScreen(Runnable quit) {
		super(Component.literal("ReCapture replay"));
		this.quit = quit;
	}

	@Override
	protected void init() {
		int y = quit == null ? height - 28 : 6; // keep the recorded HUD visible
		play = addRenderableWidget(Button.builder(Component.empty(), b -> session().togglePlay())
				.bounds(8, y, 50, 20).build());
		speed = addRenderableWidget(Button.builder(Component.empty(), b -> session().cycleSpeed())
				.bounds(62, y, 40, 20).build());
		timeline = addRenderableWidget(new Timeline(106, y, width - 114));
		timeline.active = quit == null; // no seeking in world playback yet
		hidden = exporting;
		play.visible = speed.visible = timeline.visible = !hidden;
		if (recorded != null) {
			recorded.resize(width, height);
		}
	}

	private static ReplaySession session() {
		return ReplaySession.active();
	}

	@Override
	public void tick() {
		ReplaySession session = session();
		if (session == null) {
			if (quit == null) {
				onClose();
			}
			return;
		}
		if (quit != null) {
			followRecordedScreen(session.ui());
		}
		warning = session.tick(minecraft) ? ""
				: "Paused: needs spectator mode and the same dimension. Seek back, or press Esc.";
	}

	/** Nothing of the controls may appear in the video. */
	public void startExport() {
		exporting = true;
		hidden = true;
		play.visible = speed.visible = timeline.visible = false;
	}

	/** Called for screen changes while these controls are open. True means handled here. */
	public boolean intercept(Screen next) {
		if (quit == null || leaving) {
			return false;
		}
		if (next == null) {
			recorded = null;
			return true;
		}
		if (next instanceof AbstractContainerScreen || next instanceof DeathScreen) {
			show(next);
			return true;
		}
		return false;
	}

	private void show(Screen next) {
		recorded = next;
		recordedAge = 0;
		recordedConfirmed = false;
		next.init(width, height); // may replace itself, as the creative inventory does
	}

	private void followRecordedScreen(UiState ui) {
		minecraft.debugEntries.setOverlayVisible(ui.debug());
		if (minecraft.player == null) {
			return;
		}
		if (recorded instanceof DeathScreen) {
			if (minecraft.player.getHealth() > 0) {
				recorded = null;
			}
		} else if (ui.screen() == UiState.INVENTORY) {
			if (!(recorded instanceof AbstractContainerScreen)) {
				show(new InventoryScreen(minecraft.player));
			}
		} else if (ui.screen() == UiState.PAUSE) {
			if (!(recorded instanceof PauseScreen)) {
				show(new PauseScreen(true));
			}
		} else if (ui.screen() == UiState.ADVANCEMENTS) {
			if (!(recorded instanceof AdvancementsScreen)) {
				show(new AdvancementsScreen(minecraft.getConnection().getAdvancements()));
			}
		} else if (ui.screen() == UiState.CHAT) {
			if (!(recorded instanceof ChatScreen)) {
				show(new ChatScreen("", false));
			}
		}
		if (recorded == null) {
			return;
		}
		recordedConfirmed |= ui.screen() != UiState.NONE;
		// A container opens from its packet slightly before the recorded state says so.
		if (ui.screen() == UiState.NONE && !(recorded instanceof DeathScreen)
				&& (recordedConfirmed || ++recordedAge > 10)) {
			recorded = null;
			minecraft.player.containerMenu = minecraft.player.inventoryMenu;
		} else {
			recorded.tick();
			ScreenStates.apply(recorded, ui);
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		ReplaySession session = session();
		if (session == null) {
			return;
		}
		if (recorded != null) {
			UiState ui = session.ui();
			recorded.renderWithTooltipAndSubtitles(graphics, Math.round(width / 2f + ui.mouseX()),
					Math.round(height / 2f + ui.mouseY()), delta);
			graphics.nextStratum(); // controls go on top
		}
		if (hidden) {
			return;
		}
		play.setMessage(Component.literal(session.playing() ? "Pause" : "Play"));
		speed.setMessage(Component.literal(session.speed() + "x"));
		timeline.sync(session);
		super.render(graphics, mouseX, mouseY, delta);
		graphics.drawCenteredString(font, warning, width / 2, quit == null ? height - 42 : 30, 0xFFFF5555);
	}

	/** Keep the world sharp: no blur or darkening. */
	@Override
	public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
	}

	@Override
	public boolean keyPressed(KeyEvent event) {
		ReplaySession session = session();
		if (session == null || exporting) {
			return super.keyPressed(event); // only Esc does anything while exporting
		}
		switch (event.key()) {
			case GLFW.GLFW_KEY_SPACE -> session.togglePlay();
			case GLFW.GLFW_KEY_LEFT -> session.seek(session.time() - 5_000_000L);
			case GLFW.GLFW_KEY_RIGHT -> session.seek(session.time() + 5_000_000L);
			case GLFW.GLFW_KEY_UP -> session.changeSpeed(1);
			case GLFW.GLFW_KEY_DOWN -> session.changeSpeed(-1);
			case GLFW.GLFW_KEY_COMMA -> session.step(-1);
			case GLFW.GLFW_KEY_PERIOD -> session.step(1);
			case GLFW.GLFW_KEY_H -> {
				hidden = !hidden;
				play.visible = speed.visible = timeline.visible = !hidden;
			}
			default -> {
				return super.keyPressed(event);
			}
		}
		return true;
	}

	@Override
	public void removed() {
		if (quit == null) {
			ReplaySession.stop(minecraft);
		}
	}

	@Override
	public void onClose() {
		if (quit == null) {
			super.onClose();
		} else {
			leaving = true;
			quit.run();
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}

	private static final class Timeline extends AbstractSliderButton {
		Timeline(int x, int y, int width) {
			super(x, y, width, 20, Component.empty(), 0);
		}

		void sync(ReplaySession session) {
			value = session.duration() == 0 ? 0 : (double) session.time() / session.duration();
			updateMessage();
		}

		@Override
		protected void updateMessage() {
			ReplaySession session = ReplaySession.active();
			if (session != null) {
				setMessage(Component.literal(clock(session.time()) + " / " + clock(session.duration())));
			}
		}

		@Override
		protected void applyValue() {
			ReplaySession session = ReplaySession.active();
			if (session != null) {
				session.seek((long) (value * session.duration()));
			}
		}

		private static String clock(long micros) {
			long seconds = micros / 1_000_000L;
			return String.format(Locale.ROOT, "%02d:%02d", seconds / 60, seconds % 60);
		}
	}
}
