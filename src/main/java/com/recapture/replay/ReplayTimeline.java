package com.recapture.replay;

import com.recapture.storage.BodyState;
import com.recapture.storage.CameraSample;
import com.recapture.storage.PacketLog;
import com.recapture.storage.PlayerSample;
import com.recapture.storage.UiState;
import com.recapture.storage.RecordingReader;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Recording data loaded into memory, looked up and interpolated by time. No Minecraft classes. */
public final class ReplayTimeline {
	private static final long MAX_GAP_MICROS = 500_000;
	private static final double TELEPORT_BLOCKS = 8;

	private final List<PlayerSample> movement;
	private final List<CameraSample> camera;

	/** Camera type and pose, keyed by the time they changed. */
	private final TreeMap<Long, BodyState> local = new TreeMap<>();

	private final TreeMap<Long, UiState> screens = new TreeMap<>();

	private ReplayTimeline(List<PlayerSample> movement, List<CameraSample> camera) {
		this.movement = movement;
		this.camera = camera;
	}

	/** Reads from disk: call off the game thread. */
	public static ReplayTimeline load(Path recording) throws IOException {
		int fov = RecordingReader.readMetadata(recording).fov;
		List<PlayerSample> movement = new ArrayList<>();
		List<CameraSample> camera = new ArrayList<>();
		RecordingReader.readSamples(recording, movement::add);
		RecordingReader.readCamera(recording, camera::add);
		if (movement.isEmpty()) {
			throw new IOException("Recording has no movement data");
		}
		if (camera.isEmpty()) { // Milestone 1 recording: build a 20 Hz camera from movement
			for (PlayerSample s : movement) {
				camera.add(new CameraSample(s.timeMicros(), s.dimension(), s.x(), s.y() + s.eyeHeight(), s.z(),
						s.yaw(), s.pitch(), fov));
			}
		}
		ReplayTimeline timeline = new ReplayTimeline(movement, camera);
		if (Files.exists(recording.resolve("world").resolve("packets.bin"))) {
			try (PacketLog.Cursor log = PacketLog.open(recording)) {
				for (PacketLog.Entry e = log.next(); e != null; e = log.next()) {
					if (e.kind() == PacketLog.LOCAL && e.data().length >= 2) {
						timeline.local.put(e.micros(), BodyState.fromBytes(e.data()));
					} else if (e.kind() == PacketLog.UI && e.data().length >= 10) {
						timeline.screens.put(e.micros(), UiState.fromBytes(e.data()));
					}
				}
			}
		}
		return timeline;
	}

	/** Smoothly interpolated; first person and standing for older recordings. */
	public BodyState bodyAt(long time) {
		Map.Entry<Long, BodyState> before = local.floorEntry(time);
		if (before == null) {
			before = local.firstEntry();
		}
		if (before == null) {
			return new BodyState(0, 0, false, Float.NaN, Float.NaN, 0, 0);
		}
		BodyState a = before.getValue();
		Map.Entry<Long, BodyState> after = local.higherEntry(time);
		if (after == null || time <= before.getKey() || after.getKey() - before.getKey() > MAX_GAP_MICROS) {
			return a;
		}
		BodyState b = after.getValue();
		float t = (float) (time - before.getKey()) / (after.getKey() - before.getKey());
		return new BodyState(a.camera(), a.pose(), a.crouching(), angle(a.bodyYaw(), b.bodyYaw(), t),
				angle(a.headYaw(), b.headYaw(), t),
				a.walkPosition() + (b.walkPosition() - a.walkPosition()) * t,
				a.walkSpeed() + (b.walkSpeed() - a.walkSpeed()) * t);
	}

	/** The open screen, with the mouse moving smoothly while the screen stays the same. */
	public UiState uiAt(long time) {
		Map.Entry<Long, UiState> before = screens.floorEntry(time);
		if (before == null) {
			return new UiState(UiState.NONE, false, 0, 0);
		}
		UiState a = before.getValue();
		Map.Entry<Long, UiState> after = screens.higherEntry(time);
		if (after == null || after.getValue().screen() != a.screen()
				|| after.getKey() - before.getKey() > MAX_GAP_MICROS) {
			return a;
		}
		UiState b = after.getValue();
		float t = (float) (time - before.getKey()) / (after.getKey() - before.getKey());
		return new UiState(a.screen(), a.debug(), a.mouseX() + (b.mouseX() - a.mouseX()) * t,
				a.mouseY() + (b.mouseY() - a.mouseY()) * t);
	}

	/** Like playerAt, but moving smoothly between ticks. */
	public PlayerSample smoothPlayerAt(long time) {
		PlayerSample a = playerAt(time);
		PlayerSample b = playerAt(a.timeMicros() + 75_000);
		long gap = b.timeMicros() - a.timeMicros();
		double dx = b.x() - a.x(), dy = b.y() - a.y(), dz = b.z() - a.z();
		if (gap <= 0 || time <= a.timeMicros() || !a.dimension().equals(b.dimension())
				|| dx * dx + dy * dy + dz * dz > TELEPORT_BLOCKS * TELEPORT_BLOCKS) {
			return a;
		}
		double t = Math.min(1, (double) (time - a.timeMicros()) / gap);
		return new PlayerSample(time, a.dimension(), a.x() + dx * t, a.y() + dy * t, a.z() + dz * t,
				angle(a.yaw(), b.yaw(), t), angle(a.pitch(), b.pitch(), t), a.eyeHeight(), a.paused());
	}

	public long durationMicros() {
		return Math.max(movement.get(movement.size() - 1).timeMicros(), camera.get(camera.size() - 1).timeMicros());
	}

	public PlayerSample playerAt(long time) {
		int low = 0, high = movement.size() - 1;
		while (low < high) {
			int mid = (low + high + 1) >>> 1;
			if (movement.get(mid).timeMicros() <= time) {
				low = mid;
			} else {
				high = mid - 1;
			}
		}
		return movement.get(low);
	}

	public CameraSample cameraAt(long time) {
		int low = 0, high = camera.size() - 1;
		while (low < high) {
			int mid = (low + high + 1) >>> 1;
			if (camera.get(mid).timeMicros() <= time) {
				low = mid;
			} else {
				high = mid - 1;
			}
		}
		CameraSample a = camera.get(low);
		if (time <= a.timeMicros() || low + 1 >= camera.size()) {
			return a;
		}
		CameraSample b = camera.get(low + 1);
		long gap = b.timeMicros() - a.timeMicros();
		double dx = b.x() - a.x(), dy = b.y() - a.y(), dz = b.z() - a.z();
		// Never glide across a portal, teleport or gap in the data.
		if (gap <= 0 || gap > MAX_GAP_MICROS || !a.dimension().equals(b.dimension())
				|| dx * dx + dy * dy + dz * dz > TELEPORT_BLOCKS * TELEPORT_BLOCKS) {
			return a;
		}
		double t = (double) (time - a.timeMicros()) / gap;
		return new CameraSample(time, a.dimension(), a.x() + dx * t, a.y() + dy * t, a.z() + dz * t,
				angle(a.yaw(), b.yaw(), t), angle(a.pitch(), b.pitch(), t), (float) (a.fov() + (b.fov() - a.fov()) * t));
	}

	/** Interpolates along the shortest way round the circle. */
	private static float angle(float from, float to, double t) {
		float delta = ((to - from) % 360 + 540) % 360 - 180;
		return (float) (from + delta * t);
	}
}
