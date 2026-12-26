package com.recapture.storage;

/** One timestamped player state. Position is the feet position. */
public record PlayerSample(long timeMicros, String dimension, double x, double y, double z,
		float yaw, float pitch, float eyeHeight, boolean paused) implements Sample {
}
