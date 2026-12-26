package com.recapture.ui;

import com.recapture.recorder.RecordingManager;
import com.recapture.replay.ReplaySession;
import com.recapture.replay.ReplayTimeline;
import com.recapture.storage.RecordingReader;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/** Loads a recording in the background and opens the replay on a later tick. */
public final class ReplayLauncher {
	private final Path root;
	private final RecordingManager recorder;
	private CompletableFuture<ReplayTimeline> loading;

	public ReplayLauncher(Path root, RecordingManager recorder) {
		this.root = root;
		this.recorder = recorder;
	}

	public void openList(Minecraft client) {
		client.setScreen(new RecordingListScreen(root, this::load));
	}

	/** @param name directory name, or null for the newest. */
	public void load(String name) {
		loading = CompletableFuture.supplyAsync(() -> {
			try {
				List<String> names = RecordingReader.list(root);
				String target = name != null ? name : names.stream().findFirst().orElse(null);
				if (target == null || !names.contains(target)) {
					throw new IOException("Recording not found");
				}
				return ReplayTimeline.load(root.resolve(target));
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	/** Waiting for a tick also lets the chat screen close first after a command. */
	public void tick(Minecraft client) {
		if (loading == null || !loading.isDone() || client.screen != null) {
			return;
		}
		CompletableFuture<ReplayTimeline> done = loading;
		loading = null;
		String problem;
		try {
			problem = recorder.isRecording() ? "Stop recording first" : ReplaySession.start(client, done.join());
		} catch (RuntimeException e) {
			problem = "Could not load: " + (e.getCause() != null ? e.getCause().getMessage() : e.getMessage());
		}
		if (problem == null) {
			client.setScreen(new ReplayScreen());
		} else if (client.player != null) {
			client.player.displayClientMessage(Component.literal("[ReCapture] " + problem), false);
		}
	}
}
