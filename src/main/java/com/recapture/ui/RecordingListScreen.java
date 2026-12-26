package com.recapture.ui;

import com.recapture.storage.RecordingReader;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

/** The newest recordings, one button each. */
public final class RecordingListScreen extends Screen {
	private final Path root;
	private final Consumer<String> onPick;
	private boolean empty;

	public RecordingListScreen(Path root, Consumer<String> onPick) {
		super(Component.literal("ReCapture recordings"));
		this.root = root;
		this.onPick = onPick;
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
		int shown = Math.min(names.size(), Math.max(1, (height - 50) / 22));
		for (int i = 0; i < shown; i++) {
			String name = names.get(i);
			addRenderableWidget(Button.builder(Component.literal(name), b -> {
				onClose();
				onPick.accept(name);
			}).bounds(width / 2 - 130, 32 + i * 22, 260, 20).build());
		}
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.render(graphics, mouseX, mouseY, delta);
		graphics.drawCenteredString(font, empty ? "No recordings yet" : "Choose a recording", width / 2, 16, 0xFFFFFFFF);
	}

	@Override
	public boolean isPauseScreen() {
		return false;
	}
}
