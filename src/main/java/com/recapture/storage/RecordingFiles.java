package com.recapture.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

/** Layout and constants of the .rcr directory. */
final class RecordingFiles {
	static final int FILE_MAGIC = 0x52435250; // "RCRP"
	static final int CHUNK_MAGIC = 0x43484E4B; // "CHNK"
	static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();

	private RecordingFiles() {
	}

	static Path movement(Path recording) {
		return recording.resolve("player").resolve("movement.bin");
	}

	static Path camera(Path recording) {
		return recording.resolve("camera").resolve("frames.bin");
	}

	static Path metadata(Path recording) {
		return recording.resolve("metadata.json");
	}

	/** Writes to a temp file first so a crash cannot leave half a metadata.json. */
	static void writeMetadata(Path recording, RecordingMetadata data) throws IOException {
		Path temp = recording.resolve("metadata.json.tmp");
		Files.writeString(temp, GSON.toJson(data), StandardCharsets.UTF_8);
		try {
			Files.move(temp, metadata(recording), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
		} catch (AtomicMoveNotSupportedException e) {
			Files.move(temp, metadata(recording), StandardCopyOption.REPLACE_EXISTING);
		}
	}
}
