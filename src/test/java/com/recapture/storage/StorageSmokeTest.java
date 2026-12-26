package com.recapture.storage;

import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

public final class StorageSmokeTest {
	public static void main(String[] args) throws Exception {
		Path root = Files.createTempDirectory("rcr-test");
		Path dir = root.resolve("test.rcr");
		AtomicReference<IOException> error = new AtomicReference<>();
		RecordingWriter writer = new RecordingWriter(dir, new RecordingMetadata(), error::set);

		List<PlayerSample> written = new ArrayList<>();
		for (int i = 0; i < 250; i++) {
			String dimension = i < 130 ? "minecraft:overworld" : "minecraft:the_nether";
			PlayerSample s = new PlayerSample(i * 50_000L, dimension, i, 64, -i, i * 2f, 10f, 1.62f, i % 7 == 0);
			written.add(s);
			check(writer.offer(s), "offer rejected");
		}
		writer.close();
		writer.awaitClose(10_000);
		check(error.get() == null, "writer error: " + error.get());

		List<PlayerSample> read = new ArrayList<>();
		check(!RecordingReader.readSamples(dir, read::add), "reported damaged");
		check(read.equals(written), "round trip mismatch");
		RecordingReader.Summary summary = RecordingReader.summarize(dir);
		check("complete".equals(summary.metadata().status), "status");
		check(summary.samples() == 250 && summary.dimensions().size() == 2, "summary");
		check(RecordingReader.list(root).equals(List.of("test.rcr")), "list");

		// Simulate a crash mid-write: cut off the end of the file.
		try (RandomAccessFile file = new RandomAccessFile(RecordingFiles.movement(dir).toFile(), "rw")) {
			file.setLength(file.length() - 10);
		}
		read.clear();
		check(RecordingReader.readSamples(dir, read::add), "truncation not detected");
		check(!read.isEmpty() && read.size() < 250 && read.equals(written.subList(0, read.size())), "recovery");
		System.out.println("Storage test passed (recovered " + read.size() + "/250 after truncation)");
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}
}
