package com.recapture.export;

import com.mojang.blaze3d.platform.NativeImage;
import com.recapture.mixin.WindowAccessor;
import com.recapture.storage.RecordingMetadata;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;

import java.io.IOException;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;

/** One running export: fixed time steps, chosen resolution, frames handed to FFmpeg. */
public final class VideoExport {
	private static final long WARMUP_MILLIS = 5_000; // lets chunks appear before the first frame
	private static VideoExport active;
	private static long timeOffset; // keeps game time from running backwards after an export
	private static long virtualMillis;

	private final ExportSettings settings;
	private final FFmpegExporter encoder;
	private final long durationMicros;
	private final long startedAt = System.currentTimeMillis();
	private final int windowWidth;
	private final int windowHeight;
	private final int guiScale;
	private final int frameLimit;
	private final boolean vsync;
	private final boolean pauseOnLostFocus;
	private long requested; // frames asked from the GPU
	private int pending; // asked but not yet arrived
	private long closingFrames; // keeps the clock moving after the last capture
	private final int renderWidth;
	private final int renderHeight;
	private long titleAt;
	// Since the last report: where the time goes.
	private long reportAt = System.currentTimeMillis();
	private int drawn, captured, waitingForGpu, waitingForEncoder;
	private long receiveNanos, encoderMillisBefore;

	private VideoExport(Minecraft client, ExportSettings settings, FFmpegExporter encoder,
			RecordingMetadata recorded, long durationMicros) {
		this.settings = settings;
		this.encoder = encoder;
		this.renderWidth = settings.renderWidth(recorded);
		this.renderHeight = settings.renderHeight(recorded);
		this.durationMicros = durationMicros;
		this.windowWidth = client.getWindow().getWidth();
		this.windowHeight = client.getWindow().getHeight();
		this.guiScale = client.options.guiScale().get();
		this.frameLimit = client.options.framerateLimit().get();
		this.vsync = client.options.enableVsync().get();
		this.pauseOnLostFocus = client.options.pauseOnLostFocus;

		// Scale the interface with the resolution, so it looks the same size as when recorded.
		int recordedScale = recorded.guiScale;
		int fits = 1;
		while (recorded.windowWidth / (fits + 1) >= 320 && recorded.windowHeight / (fits + 1) >= 240) {
			fits++;
		}
		recordedScale = recordedScale == 0 ? fits : Math.min(recordedScale, fits);
		int scale = Math.max(1, Math.round(recordedScale * (float) renderHeight / Math.max(1, recorded.windowHeight)));

		client.options.framerateLimit().set(260); // unlimited
		client.options.enableVsync().set(false);
		client.options.pauseOnLostFocus = false;
		client.options.guiScale().set(scale);
		resize(client, renderWidth, renderHeight);
		virtualMillis = System.nanoTime() / 1_000_000L + timeOffset;
	}

	public static void start(Minecraft client, ExportSettings settings, Path output, RecordingMetadata recorded,
			long durationMicros) throws IOException {
		active = new VideoExport(client, settings, new FFmpegExporter(settings, output, settings.renderWidth(recorded),
				settings.renderHeight(recorded)), recorded, durationMicros);
	}

	public static VideoExport active() {
		return active;
	}

	/** Replaces the clock of the game's tick timer. */
	public static long gameMillis(long real) {
		if (active == null) {
			return real + timeOffset;
		}
		return virtualMillis + (active.requested + active.closingFrames) * 1000L / active.settings.fps;
	}

	/** Position in the recording of the frame being drawn. */
	public long replayMicros() {
		return Math.min(durationMicros, requested * 1_000_000L / settings.fps);
	}

	/** Called after each frame is fully drawn. */
	public void frameDrawn(Minecraft client) {
		if (System.currentTimeMillis() - startedAt < WARMUP_MILLIS) {
			return;
		}
		if (finished()) {
			// The export is closed from a game tick, and ticks only happen if time moves.
			closingFrames++;
			return;
		}
		report();
		drawn++;
		if (done() || pending >= 3 || !encoder.ready()) {
			if (!encoder.ready()) {
				waitingForEncoder++;
			} else if (pending >= 3) {
				waitingForGpu++;
			}
			return; // not advancing: the next rendered frame shows the same moment
		}
		if (client.getWindow().getWidth() != renderWidth || client.getWindow().getHeight() != renderHeight) {
			resize(client, renderWidth, renderHeight); // the real window was resized
			return;
		}
		requested++;
		pending++;
		captured++;
		Screenshot.takeScreenshot(client.getMainRenderTarget(), this::receive);
		if (System.currentTimeMillis() - titleAt >= 1000) {
			titleAt = System.currentTimeMillis();
			double seconds = Math.max(1, (titleAt - startedAt - WARMUP_MILLIS) / 1000.0);
			client.getWindow().setTitle(String.format(java.util.Locale.ROOT,
					"ReCapture export %d%% at %.1f frames/s (Esc cancels)",
					replayMicros() * 100 / Math.max(1, durationMicros), requested / seconds));
		}
	}

	/** Writes one line to latest.log every 5 seconds. */
	private void report() {
		long now = System.currentTimeMillis();
		double seconds = (now - reportAt) / 1000.0;
		if (seconds < 5) {
			return;
		}
		long encoderMillis = encoder.busyMillis();
		int frames = Math.max(1, captured);
		org.slf4j.LoggerFactory.getLogger("ReCapture").info(String.format(java.util.Locale.ROOT,
				"Export timing %dx%d: drawn %.1f/s, captured %.1f/s, waited for GPU %d, for encoder %d, "
						+ "copy %.1f ms/frame, FFmpeg pipe %.1f ms/frame",
				renderWidth, renderHeight, drawn / seconds, captured / seconds, waitingForGpu, waitingForEncoder,
				receiveNanos / 1e6 / frames, (encoderMillis - encoderMillisBefore) / (double) frames));
		reportAt = now;
		encoderMillisBefore = encoderMillis;
		receiveNanos = 0;
		drawn = captured = waitingForGpu = waitingForEncoder = 0;
	}

	private void receive(NativeImage image) {
		long began = System.nanoTime();
		try (image) {
			pending--;
			if (active == this) {
				encoder.add(image.getPixelsABGR());
			}
			receiveNanos += System.nanoTime() - began;
		}
	}

	private boolean done() {
		return requested * 1_000_000L / settings.fps > durationMicros;
	}

	/** True when every frame has been handed over, or FFmpeg has stopped. */
	public boolean finished() {
		return encoder.failed() || done() && pending == 0;
	}

	/** Restores the window and settings. The future gives a message for the player. */
	public CompletableFuture<String> stop(Minecraft client) {
		active = null;
		long next = virtualMillis + (requested + closingFrames) * 1000L / settings.fps;
		timeOffset = Math.max(timeOffset, next - System.nanoTime() / 1_000_000L);
		client.options.framerateLimit().set(frameLimit);
		client.options.enableVsync().set(vsync);
		client.options.pauseOnLostFocus = pauseOnLostFocus;
		client.options.guiScale().set(guiScale);
		resize(client, windowWidth, windowHeight);
		client.updateTitle();
		if (done() && pending == 0) {
			return CompletableFuture.supplyAsync(encoder::finish);
		}
		boolean failed = encoder.failed();
		return CompletableFuture.supplyAsync(() -> {
			encoder.cancel();
			return failed ? "Export failed. See the .log file in recordings/exports" : "Export cancelled";
		});
	}

	private static void resize(Minecraft client, int width, int height) {
		WindowAccessor window = (WindowAccessor) (Object) client.getWindow();
		window.recapture$setFramebufferWidth(width);
		window.recapture$setFramebufferHeight(height);
		client.resizeDisplay();
	}
}
