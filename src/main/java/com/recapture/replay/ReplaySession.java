package com.recapture.replay;

import com.recapture.storage.CameraSample;
import com.recapture.storage.PlayerSample;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;

import java.util.UUID;
import java.util.function.Consumer;

/** The one active replay. Client thread only. */
public final class ReplaySession {
	private static final float[] SPEEDS = {0.25f, 0.5f, 1, 2, 4};
	private static ReplaySession active;

	private final ReplayTimeline timeline;
	private final String startDimension;
	private final Vec3 startPosition;
	private final boolean startHideGui;
	private final CameraType startCameraType;
	private final GameType startGameType;
	private int waitingTicks;
	private boolean world; // playing a recorded world rather than the loaded save
	private long time;
	private long lastNanos = System.nanoTime();
	private int speed = 2;
	private boolean playing = true;

	private ReplaySession(Minecraft client, ReplayTimeline timeline) {
		this.timeline = timeline;
		this.startDimension = dimension(client);
		this.startPosition = client.player.position();
		this.startHideGui = client.options.hideGui;
		this.startCameraType = client.options.getCameraType();
		this.startGameType = client.gameMode.getPlayerMode();
		client.options.hideGui = true;
		client.options.setCameraType(CameraType.FIRST_PERSON);
	}

	/** Returns null on success, otherwise why replay cannot start. */
	public static String start(Minecraft client, ReplayTimeline timeline) {
		if (client.player == null || client.level == null) {
			return "Open a world first";
		}
		if (!client.hasSingleplayerServer()) {
			return "Replay works only in singleplayer for now";
		}
		if (!timeline.playerAt(0).dimension().equals(dimension(client))) {
			return "Go to " + timeline.playerAt(0).dimension() + " first";
		}
		stop(client);
		active = new ReplaySession(client, timeline);
		// Done directly on our own integrated server, so no cheats or commands are needed.
		onServerPlayer(client, player -> player.setGameMode(GameType.SPECTATOR));
		return null;
	}

	/** For a world rebuilt from packets: forward playback only. */
	static void startWorld(Minecraft client, ReplayTimeline timeline) {
		stop(client);
		active = new ReplaySession(client, timeline);
		active.world = true;
		client.options.hideGui = false; // the recorded HUD and hand
	}

	public static void stop(Minecraft client) {
		ReplaySession session = active;
		if (session == null) {
			return;
		}
		active = null;
		client.options.hideGui = session.startHideGui;
		client.options.setCameraType(session.startCameraType);
		boolean sameDimension = client.level != null && session.startDimension.equals(dimension(client));
		Vec3 back = session.startPosition;
		// Move first, then restore the game mode, so survival never begins at the replay position.
		onServerPlayer(client, player -> {
			if (sameDimension) {
				player.teleportTo(back.x, back.y, back.z);
			}
			player.setGameMode(session.startGameType);
		});
	}

	private static void onServerPlayer(Minecraft client, Consumer<ServerPlayer> action) {
		IntegratedServer server = client.getSingleplayerServer();
		if (server == null || client.player == null) {
			return;
		}
		UUID id = client.player.getUUID();
		server.execute(() -> {
			ServerPlayer player = server.getPlayerList().getPlayer(id);
			if (player != null) {
				action.accept(player);
			}
		});
	}

	public static ReplaySession active() {
		return active;
	}

	private static String dimension(Minecraft client) {
		return client.level.dimension().identifier().toString();
	}

	/** Advances the clock by real time and returns the camera for this frame. */
	public CameraSample frame() {
		long now = System.nanoTime();
		// The clock waits until the server has switched us to spectator.
		Minecraft client = Minecraft.getInstance();
		if (playing && client.player != null && (world || client.player.isSpectator())) {
			long step = Math.min((now - lastNanos) / 1_000L, 1_000_000L);
			time += (long) (step * SPEEDS[speed]);
			if (time >= timeline.durationMicros()) {
				time = timeline.durationMicros();
				playing = false;
			}
		}
		lastNanos = now;
		if (world) {
			// Third person also makes the game draw the player and hide the hand.
			CameraType type = CameraType.values()[timeline.localAt(time)[0]];
			if (client.options.getCameraType() != type) {
				client.options.setCameraType(type);
			}
		}
		return timeline.cameraAt(time);
	}

	/**
	 * Keeps the spectator player on the recorded path so that chunks load there.
	 * Returns false if the recording is now in another dimension.
	 */
	public boolean tick(Minecraft client) {
		PlayerSample s = timeline.playerAt(time);
		if (world) {
			if (client.player != null && client.level != null && s.dimension().equals(dimension(client))) {
				client.player.setPos(s.x(), s.y(), s.z());
				client.player.setDeltaMovement(Vec3.ZERO);
				// The hand follows the player's rotation, not the camera's.
				client.player.setYRot(s.yaw());
				client.player.setXRot(s.pitch());
				client.player.setYHeadRot(s.yaw());
				client.player.setYBodyRot(s.yaw());
				client.player.setPose(Pose.values()[timeline.localAt(time)[1]]);
				animateLegs(client.player, s);
			}
			return true;
		}
		if (client.player != null && !client.player.isSpectator() && ++waitingTicks < 100) {
			return true; // still switching game mode
		}
		if (client.player == null || client.level == null || !client.player.isSpectator()
				|| !s.dimension().equals(dimension(client))) {
			playing = false;
			return false;
		}
		client.player.setPos(s.x(), s.y(), s.z());
		client.player.setDeltaMovement(Vec3.ZERO);
		return true;
	}

	private PlayerSample lastBody;

	/** Moving by setPos does not swing the legs, so drive the walk animation from the path. */
	private void animateLegs(LocalPlayer player, PlayerSample now) {
		double moved = lastBody == null ? 0 : Math.hypot(now.x() - lastBody.x(), now.z() - lastBody.z());
		lastBody = now;
		if (playing && moved > 0 && moved < 4) {
			// Raised to make up for the game's own update towards standing still in the same tick.
			player.walkAnimation.update((float) Math.min(moved / speed() * 4, 1) * 1.6f, 0.4f, 1);
		}
	}

	public float fov() {
		return timeline.cameraAt(time).fov();
	}

	public long time() {
		return time;
	}

	public long duration() {
		return timeline.durationMicros();
	}

	public boolean playing() {
		return playing;
	}

	public float speed() {
		return SPEEDS[speed];
	}

	public void togglePlay() {
		if (!world && !playing && time >= duration()) {
			time = 0;
		}
		playing = !playing;
	}

	public void seek(long micros) {
		if (!world) { // packets cannot be run backwards or skipped yet
			time = Math.max(0, Math.min(micros, duration()));
		}
	}

	/** One 60 FPS frame forwards or backwards. */
	public void step(int frames) {
		playing = false;
		seek(time + frames * 16_667L);
	}

	public void changeSpeed(int direction) {
		speed = Math.max(0, Math.min(SPEEDS.length - 1, speed + direction));
	}

	public void cycleSpeed() {
		speed = (speed + 1) % SPEEDS.length;
	}
}
