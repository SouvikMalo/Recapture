package com.recapture.ui;

import com.recapture.storage.PacketLog;
import com.recapture.storage.RecordingReader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.Supplier;

/** Reads recordings off the client thread and prints them to chat. */
public final class RecordingInfo {
	private final Path root;

	public RecordingInfo(Path root) {
		this.root = root;
	}

	public void showList() {
		async(() -> {
			try {
				List<String> names = RecordingReader.list(root);
				if (names.isEmpty()) {
					return "No recordings in " + root;
				}
				return "Recordings (newest first):\n" + String.join("\n", names.subList(0, Math.min(10, names.size())));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	/** @param name directory name, or null for the newest. */
	public void showInfo(String name) {
		async(() -> {
			try {
				List<String> names = RecordingReader.list(root);
				String target = name != null ? name : names.stream().findFirst().orElse(null);
				// Only names found in the list are opened, so no path can escape the folder.
				if (target == null || !names.contains(target)) {
					return "Recording not found";
				}
				return describe(root.resolve(target));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	static String describe(Path recording) throws IOException {
		RecordingReader.Summary s = RecordingReader.summarize(recording);
		StringBuilder text = new StringBuilder(recording.getFileName().toString());
		text.append(String.format(Locale.ROOT, "%nStatus: %s%s", s.metadata().status,
				s.damaged() ? " (damaged tail, partial data)" : ""));
		text.append(String.format(Locale.ROOT, "%nDuration: %.1f s, samples: %d, dropped: %d",
				s.durationMicros() / 1e6, s.samples(), s.metadata().samplesDropped));
		text.append(String.format(Locale.ROOT, "%nDistance: %.1f blocks, dimensions: %s",
				s.distance(), String.join(", ", s.dimensions())));
		if (s.last() != null) {
			text.append(String.format(Locale.ROOT, "%nStart: %.2f %.2f %.2f%nEnd: %.2f %.2f %.2f, yaw %.1f, pitch %.1f",
					s.first().x(), s.first().y(), s.first().z(),
					s.last().x(), s.last().y(), s.last().z(), s.last().yaw(), s.last().pitch()));
		}
		PacketLog.Stats world = PacketLog.read(recording);
		if (world == null) {
			text.append("%nWorld: not recorded (older version)".formatted());
		} else {
			text.append(String.format(Locale.ROOT, "%nWorld: %d chunks, %d packets, %.1f MB, skipped %d%s",
					world.chunks(), world.packets(), world.bytes() / 1048576.0, s.metadata().worldPacketsSkipped,
					world.damaged() || s.metadata().worldIncomplete ? " (INCOMPLETE)" : ""));
		}
		return text.toString().replace("\r", "");
	}

	private static void async(Supplier<String> work) {
		Minecraft client = Minecraft.getInstance();
		CompletableFuture.supplyAsync(work).whenComplete((text, error) -> client.execute(() -> {
			if (client.player != null) {
				String shown = error == null ? text : "Could not read recording: " + error.getCause().getMessage();
				client.player.displayClientMessage(Component.literal("[ReCapture] " + shown), false);
			}
		}));
	}
}
