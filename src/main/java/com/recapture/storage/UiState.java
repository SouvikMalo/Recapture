package com.recapture.storage;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;

/**
 * Which screen was open and what it showed. Mouse position is in GUI pixels from the centre.
 * tab, text, cursor and scroll mean something only for screens that have them.
 */
public record UiState(int screen, boolean debug, float mouseX, float mouseY, String tab, String text,
		int cursor, double scrollX, double scrollY) {
	public static final int NONE = 0, INVENTORY = 1, PAUSE = 2, ADVANCEMENTS = 3, CONTAINER = 4, CHAT = 5;

	public UiState withMouse(float x, float y) {
		return new UiState(screen, debug, x, y, tab, text, cursor, scrollX, scrollY);
	}

	public byte[] toBytes() {
		try {
			ByteArrayOutputStream bytes = new ByteArrayOutputStream(64);
			DataOutputStream out = new DataOutputStream(bytes);
			out.writeByte(screen);
			out.writeBoolean(debug);
			out.writeFloat(mouseX);
			out.writeFloat(mouseY);
			out.writeUTF(tab);
			out.writeUTF(text);
			out.writeInt(cursor);
			out.writeDouble(scrollX);
			out.writeDouble(scrollY);
			return bytes.toByteArray();
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}

	/** Also reads the 10 byte form written by 0.9.0. */
	public static UiState fromBytes(byte[] data) {
		try {
			DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
			int screen = in.readByte();
			boolean debug = in.readBoolean();
			float x = in.readFloat(), y = in.readFloat();
			if (data.length == 10) {
				return new UiState(screen, debug, x, y, "", "", 0, 0, 0);
			}
			return new UiState(screen, debug, x, y, in.readUTF(), in.readUTF(), in.readInt(), in.readDouble(),
					in.readDouble());
		} catch (IOException e) {
			throw new UncheckedIOException(e);
		}
	}
}
