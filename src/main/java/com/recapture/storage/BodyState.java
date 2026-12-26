package com.recapture.storage;

import java.nio.ByteBuffer;

/** How the player's own body looked at one tick. */
public record BodyState(int camera, int pose, boolean crouching, float bodyYaw, float headYaw,
		float walkPosition, float walkSpeed) {
	public byte[] toBytes() {
		return ByteBuffer.allocate(19).put((byte) camera).put((byte) pose).put((byte) (crouching ? 1 : 0))
				.putFloat(bodyYaw).putFloat(headYaw).putFloat(walkPosition).putFloat(walkSpeed).array();
	}

	/** Recordings from 0.7.0 only have camera and pose; their angles are NaN. */
	public static BodyState fromBytes(byte[] data) {
		if (data.length < 19) {
			return new BodyState(data[0], data[1], data[1] == 5, Float.NaN, Float.NaN, 0, 0);
		}
		ByteBuffer in = ByteBuffer.wrap(data);
		return new BodyState(in.get(), in.get(), in.get() != 0, in.getFloat(), in.getFloat(), in.getFloat(), in.getFloat());
	}
}
