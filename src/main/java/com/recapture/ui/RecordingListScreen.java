package com.recapture.ui;

import com.recapture.storage.RecordingReader;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/** The newest recordings, one button each. */
public final class RecordingListScreen extends Screen {
	private final Path root;
	private final Consumer<String> onPick;
	private final Screen parent; // non-null when opened from the title screen
	private String details = "";
	private boolean empty;
	private Consumer<String> onPlay;
	private Consumer<String> onExport;
	private Button exportButton;
	private Button playButton;
	private String selected;

	public RecordingListScreen(Path root, Consumer<String> onPick) {
		super(Component.literal("ReCapture recordings"));
		this.root = root;
		this.onPick = onPick;
		this.parent = null;
	}

	/** Title screen version: shows recording details, since there is no world to replay in. */
	public RecordingListScreen(Path root, Screen parent, Consumer<String> onPlay, Consumer<String> onExport) {
		super(Component.literal("ReCapture recordings"));
		this.root = root;
		this.onPick = null;
		this.parent = parent;
		this.onPlay = onPlay;
		this.onExport = onExport;
	}

	@Override
	protected void init() {
		List<String> names;
		try {
			names = RecordingReader.list(root);
		} catch (IOException e) {
			names = List.of();
		}
		empty = names.isEmpty();
		int shown = Math.min(names.size(), Math.max(1, (height - (parent == null ? 50 : 150)) / 22));
		for (int i = 0; i < shown; i++) {
			String name = names.get(i);
			addRenderableWidget(Button.builder(Component.literal(name), b -> {
				if (parent == null) {
					onClose();
					onPick.accept(name);
				} else {
					showDetails(name);
				}
			}).bounds(width / 2 - 130, 32 + i * 22, 260, 20).build());
		}
		if (parent != null) {
			addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
					.bounds(width / 2 - 154, height - 26, 100, 20).build());
			playButton = addRenderableWidget(Button.builder(Component.literal("Play"), b -> onPlay.accept(selected))
					.bounds(width / 2 - 50, height - 26, 100, 20).build());
			exportButton = addRenderableWidget(Button.builder(Component.literal("Export"), b -> onExport.accept(selected))
					.bounds(width / 2 + 54, height - 26, 100, 20).build());
			exportButton.active = selected != null;
			playButton.active = selected != null;
		}
	}

	private void showDetails(String name) {
		details = "Reading...";
		selected = name;
		playButton.active = true;
		exportButton.active = true;
		CompletableFuture.supplyAsync(() -> {
			try {
				return RecordingInfo.describe(root.resolve(name));
			} catch (IOException e) {
				return "Could not read: " + e.getMessage();
			}
		}).thenAccept(text -> minecraft.execute(() -> details = text));
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.render(graphics, mouseX, mouseY, delta);
		graphics.drawCenteredString(font, empty ? "No recordings yet" : "Choose a recording", width / 2, 16, 0xFFFFFFFF);
		if (parent != null) {
			int y = height - 108;
			for (String line : details.split("\n")) {
				graphics.drawCenteredString(font, line, width / 2, y, 0xFFCCCCCC);
				y += 11;
			}
		}
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
