package com.recapture.recorder;

import com.recapture.storage.CameraSample;
import com.recapture.storage.PacketLog;
import com.recapture.storage.RecordingMetadata;
import com.recapture.storage.RecordingWriter;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.nio.file.Path;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Recording lifecycle. All methods must be called on the client thread. */
public final class RecordingManager {
	private static final Logger LOGGER = LoggerFactory.getLogger("ReCapture");
	private static final DateTimeFormatter NAME = DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS");

	private final Path root;
	private final Consumer<Path> onSaved;
	private RecordingWriter writer;
	private RecordingWriter lastWriter;
	private long startNanos;
	private long lastFrameNanos;
	private RecordingMetadata current;
	private PacketLog lastWorldLog;
	private boolean warned;

	public RecordingManager(Path root, Consumer<Path> onSaved) {
		this.root = root;
		this.onSaved = onSaved;
	}

	public boolean isRecording() {
		return writer != null;
	}

	/** Called once per rendered frame with the final camera. */
	public void frame(String dimension, double x, double y, double z, float yaw, float pitch, float fov) {
		if (writer == null) {
			return;
		}
		PacketCapture.INSTANCE.local(Minecraft.getInstance());
		long now = System.nanoTime();
		if (now - lastFrameNanos < 8_000_000L) {
			return; // cap at 125 per second
		}
		lastFrameNanos = now;
		writer.offer(new CameraSample((now - startNanos) / 1_000L, dimension, x, y, z, yaw, pitch, fov));
	}

	public long elapsedSeconds() {
		return writer == null ? 0 : (System.nanoTime() - startNanos) / 1_000_000_000L;
	}

	public void toggle(Minecraft client) {
		if (isRecording()) {
			stop(client);
		} else {
			start(client);
		}
	}

	public void start(Minecraft client) {
		if (isRecording() || client.player == null || client.level == null) {
			return;
		}
		OffsetDateTime now = OffsetDateTime.now();
		String mode = client.hasSingleplayerServer() ? "singleplayer" : "multiplayer";
		// Timestamp first so that sorting by name sorts by age.
		Path directory = root.resolve(NAME.format(now) + "_" + mode + ".rcr");

		RecordingMetadata metadata = new RecordingMetadata();
		metadata.startedAt = now.toString();
		metadata.minecraftVersion = version("minecraft");
		metadata.modVersion = version("recapture");
		metadata.multiplayer = !client.hasSingleplayerServer();
		metadata.windowWidth = client.getWindow().getWidth();
		metadata.windowHeight = client.getWindow().getHeight();
		metadata.guiScale = client.options.guiScale().get();
		metadata.fov = client.options.fov().get();

		startNanos = System.nanoTime();
		warned = false;
		RecordingWriter[] created = new RecordingWriter[1];
		created[0] = new RecordingWriter(directory, metadata,
				error -> client.execute(() -> closed(client, created[0], directory, error)));
		writer = created[0];
		current = metadata;
		PacketCapture.INSTANCE.start(client, directory, startNanos);
		message(client, "Recording started: " + directory.getFileName());
	}

	public void stop(Minecraft client) {
		if (writer == null) {
			return;
		}
		current.worldPacketsSkipped = PacketCapture.INSTANCE.skipped();
		current.worldIncomplete = PacketCapture.INSTANCE.incomplete();
		lastWorldLog = PacketCapture.INSTANCE.stop();
		writer.close(); // after the fields above, so the writer thread sees them
		lastWriter = writer;
		writer = null;
		message(client, "Recording stopped, saving...");
	}

	public void tick(Minecraft client) {
		if (writer == null || client.player == null || client.level == null) {
			return;
		}
		PacketCapture.INSTANCE.tick(client);
		long micros = (System.nanoTime() - startNanos) / 1_000L;
		if (!writer.offer(PlayerRecorder.sample(client, micros)) && !warned) {
			warned = true;
			message(client, "WARNING: recording degraded, the disk cannot keep up");
		}
	}

	/** Called while the game closes: the only place allowed to wait for the disk. */
	public void shutdown(Minecraft client) {
		stop(client);
		if (lastWriter != null) {
			lastWriter.awaitClose(5000);
		}
		if (lastWorldLog != null) {
			lastWorldLog.awaitClose(10_000);
		}
	}

	private void closed(Minecraft client, RecordingWriter finished, Path directory, IOException error) {
		if (error != null) {
			LOGGER.error("Recording failed: {}", directory, error);
			if (writer == finished) {
				writer = null; // e.g. disk full while still recording
				PacketCapture.INSTANCE.stop();
			}
			message(client, "Recording FAILED: " + error.getMessage());
			return;
		}
		message(client, "Saved: " + directory);
		onSaved.accept(directory);
	}

	private static String version(String modId) {
		return FabricLoader.getInstance().getModContainer(modId)
				.map(mod -> mod.getMetadata().getVersion().getFriendlyString())
				.orElse("unknown");
	}

	private static void message(Minecraft client, String text) {
		LOGGER.info(text);
		if (client.player != null) {
			client.player.displayClientMessage(Component.literal("[ReCapture] " + text), false);
		}
	}
}
