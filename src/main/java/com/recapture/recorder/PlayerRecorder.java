package com.recapture.recorder;

import com.recapture.storage.PlayerSample;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/** Reads the local player's state. Runs on the client thread once per tick. */
final class PlayerRecorder {
	private PlayerRecorder() {
	}

	static PlayerSample sample(Minecraft client, long timeMicros) {
		LocalPlayer player = client.player;
		return new PlayerSample(timeMicros, client.level.dimension().identifier().toString(),
				player.getX(), player.getY(), player.getZ(),
				player.getYRot(), player.getXRot(), player.getEyeHeight(), client.isPaused());
	}
}
