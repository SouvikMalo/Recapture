package com.recapture.ui;

import com.recapture.export.ExportSettings;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

import java.nio.file.Path;
import java.util.function.Consumer;

/** Resolution, frame rate, quality and FFmpeg location. */
public final class ExportScreen extends Screen {
	private static final int[][] SIZES = {{1280, 720}, {1920, 1080}, {2560, 1440}, {3840, 2160}};
	private static final String[] ENCODERS = {"auto", "libx264", "h264_qsv"};

	private final Screen parent;
	private final Path file;
	private final ExportSettings settings;
	private final Consumer<ExportSettings> onStart;
	private EditBox widthBox, heightBox, fps, ffmpeg;
	private String error = "";

	public ExportScreen(Screen parent, Path file, Consumer<ExportSettings> onStart) {
		super(Component.literal("Export video"));
		this.parent = parent;
		this.file = file;
		this.settings = ExportSettings.load(file);
		this.onStart = onStart;
	}

	@Override
	protected void init() {
		int left = width / 2 - 154;
		for (int i = 0; i < SIZES.length; i++) {
			int[] size = SIZES[i];
			addRenderableWidget(Button.builder(Component.literal(size[1] + "p"), b -> {
				widthBox.setValue(Integer.toString(size[0]));
				heightBox.setValue(Integer.toString(size[1]));
			}).bounds(left + i * 78, 28, 74, 20).build());
		}
		widthBox = box(left, 62, 74, Integer.toString(settings.width));
		heightBox = box(left + 78, 62, 74, Integer.toString(settings.height));
		fps = box(left + 156, 62, 74, Integer.toString(settings.fps));
		addRenderableWidget(Button.builder(quality(), b -> {
			settings.quality = settings.quality <= 18 ? 23 : settings.quality <= 23 ? 28 : 18;
			b.setMessage(quality());
		}).bounds(left, 90, 152, 20).build());
		addRenderableWidget(Button.builder(Component.literal("CPU threads: " + settings.threads), b -> {
			settings.threads = settings.threads % Math.max(1, Runtime.getRuntime().availableProcessors()) + 1;
			b.setMessage(Component.literal("CPU threads: " + settings.threads));
		}).bounds(left + 156, 90, 152, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Encoder: " + settings.encoder), b -> {
			int next = 0;
			for (int i = 0; i < ENCODERS.length; i++) {
				if (ENCODERS[i].equals(settings.encoder)) {
					next = (i + 1) % ENCODERS.length;
				}
			}
			settings.encoder = ENCODERS[next];
			b.setMessage(Component.literal("Encoder: " + settings.encoder));
		}).bounds(left, 114, 308, 20).build());
		addRenderableWidget(Button.builder(drawing(), b -> {
			settings.upscale = !settings.upscale;
			b.setMessage(drawing());
		}).bounds(left, 180, 308, 20).build());
		ffmpeg = box(left, 150, 308, settings.ffmpeg);
		addRenderableWidget(Button.builder(Component.literal("Back"), b -> onClose())
				.bounds(left, 204, 152, 20).build());
		addRenderableWidget(Button.builder(Component.literal("Start export"), b -> submit())
				.bounds(left + 156, 204, 152, 20).build());
	}

	private Component drawing() {
		return Component.literal(settings.upscale ? "Draw: fast (recorded size, then upscale)" : "Draw: sharp (full size, slow)");
	}

	private EditBox box(int x, int y, int w, String value) {
		EditBox box = new EditBox(font, x, y, w, 20, Component.empty());
		box.setMaxLength(300);
		box.setValue(value);
		return addRenderableWidget(box);
	}

	private Component quality() {
		return Component.literal("Quality: " + (settings.quality <= 18 ? "high" : settings.quality <= 23 ? "medium" : "small file"));
	}

	private void submit() {
		try {
			settings.width = Integer.parseInt(widthBox.getValue().trim()) / 2 * 2; // encoders need even sizes
			settings.height = Integer.parseInt(heightBox.getValue().trim()) / 2 * 2;
			settings.fps = Integer.parseInt(fps.getValue().trim());
		} catch (NumberFormatException e) {
			error = "Width, height and FPS must be numbers";
			return;
		}
		if (settings.width < 320 || settings.width > 3840 || settings.height < 240 || settings.height > 2160
				|| settings.fps < 1 || settings.fps > 120) {
			error = "Use 320x240 to 3840x2160, and 1 to 120 FPS";
			return;
		}
		settings.ffmpeg = ffmpeg.getValue().trim().replace("\"", "");
		settings.save(file);
		onStart.accept(settings);
	}

	@Override
	public void onClose() {
		minecraft.setScreen(parent);
	}

	@Override
	public void render(GuiGraphics graphics, int mouseX, int mouseY, float delta) {
		super.render(graphics, mouseX, mouseY, delta);
		int left = width / 2 - 154;
		graphics.drawCenteredString(font, "Export video (no sound yet)", width / 2, 12, 0xFFFFFFFF);
		graphics.drawString(font, "Width, height, FPS", left, 52, 0xFFAAAAAA);
		graphics.drawString(font, "FFmpeg (full path to ffmpeg.exe)", left, 140, 0xFFAAAAAA);
		graphics.drawCenteredString(font, error, width / 2, 228, 0xFFFF5555);
	}
}
