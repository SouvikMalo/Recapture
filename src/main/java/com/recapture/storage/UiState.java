package com.recapture.storage;

import java.nio.ByteBuffer;

/** Which screen was open. Mouse position is in GUI pixels from the centre of the window. */
public record UiState(int screen, boolean debug, float mouseX, float mouseY) {
	public static final int NONE = 0, INVENTORY = 1, PAUSE = 2, ADVANCEMENTS = 3, CONTAINER = 4;

	public byte[] toBytes() {
		return ByteBuffer.allocate(10).put((byte) screen).put((byte) (debug ? 1 : 0))
				.putFloat(mouseX).putFloat(mouseY).array();
	}

	public static UiState fromBytes(byte[] data) {
		ByteBuffer in = ByteBuffer.wrap(data);
		return new UiState(in.get(), in.get() != 0, in.getFloat(), in.getFloat());
	}
}
