package com.recapture.storage;

import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.zip.CRC32;
import java.util.zip.InflaterInputStream;

/** Reads .rcr directories. Damaged tails are skipped: everything before them is returned. */
public final class RecordingReader {
	private static final int MAX_CHUNK_BYTES = 1 << 20;

	public record Summary(RecordingMetadata metadata, long samples, long durationMicros, Set<String> dimensions,
			double distance, PlayerSample first, PlayerSample last, boolean damaged) {
	}

	private RecordingReader() {
	}

	public static RecordingMetadata readMetadata(Path recording) throws IOException {
		String json = Files.readString(RecordingFiles.metadata(recording), StandardCharsets.UTF_8);
		RecordingMetadata data;
		try {
			data = RecordingFiles.GSON.fromJson(json, RecordingMetadata.class);
		} catch (RuntimeException e) {
			throw new IOException("metadata.json is corrupt", e);
		}
		if (data == null) {
			throw new IOException("metadata.json is empty");
		}
		if (data.formatVersion > RecordingMetadata.FORMAT_VERSION) {
			throw new IOException("Recording needs a newer ReCapture (format " + data.formatVersion + ")");
		}
		return data;
	}

	/** Streams every readable movement sample. Returns true if the file was damaged or cut short. */
	public static boolean readSamples(Path recording, Consumer<PlayerSample> sink) throws IOException {
		return readChunks(RecordingFiles.movement(recording), (dimension, in) -> sink.accept(new PlayerSample(
				in.readLong(), dimension, in.readDouble(), in.readDouble(), in.readDouble(),
				in.readFloat(), in.readFloat(), in.readFloat(), in.readBoolean())));
	}

	/** Like readSamples, for frames. Milestone 1 recordings have none. */
	public static boolean readCamera(Path recording, Consumer<CameraSample> sink) throws IOException {
		Path file = RecordingFiles.camera(recording);
		if (!Files.exists(file)) {
			return false;
		}
		return readChunks(file, (dimension, in) -> sink.accept(new CameraSample(
				in.readLong(), dimension, in.readDouble(), in.readDouble(), in.readDouble(),
				in.readFloat(), in.readFloat(), in.readFloat())));
	}

	private interface Decoder {
		void decode(String dimension, DataInputStream in) throws IOException;
	}

	private static boolean readChunks(Path file, Decoder decoder) throws IOException {
		try (DataInputStream in = new DataInputStream(new BufferedInputStream(Files.newInputStream(file)))) {
			if (in.readInt() != RecordingFiles.FILE_MAGIC) {
				throw new IOException("Not a ReCapture data file");
			}
			if (in.readInt() > RecordingMetadata.FORMAT_VERSION) {
				throw new IOException("Recording needs a newer ReCapture");
			}
			while (true) {
				int first = in.read();
				if (first < 0) {
					return false; // clean end
				}
				int magic = (first << 24) | (in.readUnsignedByte() << 16) | in.readUnsignedShort();
				int length = in.readInt();
				int expectedCrc = in.readInt();
				if (magic != RecordingFiles.CHUNK_MAGIC || length <= 0 || length > MAX_CHUNK_BYTES) {
					return true;
				}
				byte[] payload = in.readNBytes(length);
				CRC32 crc = new CRC32();
				crc.update(payload);
				if (payload.length != length || (int) crc.getValue() != expectedCrc) {
					return true;
				}
				try (DataInputStream chunk = new DataInputStream(
						new InflaterInputStream(new ByteArrayInputStream(payload)))) {
					String dimension = chunk.readUTF();
					int count = chunk.readInt();
					for (int i = 0; i < count; i++) {
						decoder.decode(dimension, chunk);
					}
				}
			}
		} catch (EOFException e) {
			return true;
		}
	}

	public static Summary summarize(Path recording) throws IOException {
		RecordingMetadata metadata = readMetadata(recording);
		Set<String> dimensions = new LinkedHashSet<>();
		PlayerSample[] ends = new PlayerSample[2];
		long[] count = new long[1];
		double[] distance = new double[1];
		boolean damaged = readSamples(recording, s -> {
			PlayerSample previous = ends[1];
			if (previous == null) {
				ends[0] = s;
			} else if (previous.dimension().equals(s.dimension())) {
				double dx = s.x() - previous.x(), dy = s.y() - previous.y(), dz = s.z() - previous.z();
				distance[0] += Math.sqrt(dx * dx + dy * dy + dz * dz); // includes teleports
			}
			ends[1] = s;
			dimensions.add(s.dimension());
			count[0]++;
		});
		long duration = ends[1] == null ? 0 : ends[1].timeMicros();
		return new Summary(metadata, count[0], duration, dimensions, distance[0], ends[0], ends[1], damaged);
	}

	/** Recording directory names, newest first (names start with a timestamp). */
	public static List<String> list(Path root) throws IOException {
		if (!Files.isDirectory(root)) {
			return new ArrayList<>();
		}
		try (Stream<Path> files = Files.list(root)) {
			return files.filter(Files::isDirectory)
					.map(p -> p.getFileName().toString())
					.filter(n -> n.endsWith(".rcr"))
					.sorted((a, b) -> b.compareTo(a))
					.toList();
		}
	}
}
