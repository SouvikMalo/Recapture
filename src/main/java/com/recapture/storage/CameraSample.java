package com.recapture.storage;

/** One rendered frame: the final camera, including zoom and third person. */
public record CameraSample(long timeMicros, String dimension, double x, double y, double z,
		float yaw, float pitch, float fov) implements Sample {
}
