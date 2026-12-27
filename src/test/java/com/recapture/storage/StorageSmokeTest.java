package com.recapture.storage;

import com.recapture.export.ExportSettings;
import com.recapture.export.FFmpegExporter;
import com.recapture.replay.ReplayServer;
import com.recapture.replay.ReplayTimeline;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.net.SocketTimeoutException;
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
		for (int i = 0; i < 700; i++) {
			check(writer.offer(new CameraSample(i * 16_000L, "minecraft:overworld", i * 0.1, 65, 0,
					i == 0 ? 179f : -179f, 0, i == 0 ? 70f : 30f)), "offer rejected");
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

		List<CameraSample> frames = new ArrayList<>();
		check(!RecordingReader.readCamera(dir, frames::add) && frames.size() == 700, "camera round trip");
		ReplayTimeline timeline = ReplayTimeline.load(dir);
		CameraSample middle = timeline.cameraAt(8_000);
		check(Math.abs(middle.fov() - 50) < 0.01, "fov interpolation");
		check(Math.abs(Math.abs(middle.yaw()) - 180) < 0.01, "yaw must take the short way");
		check(timeline.playerAt(timeline.durationMicros()).equals(written.get(249)), "player lookup");

		// Milestone 1 recordings have no camera file.
		Files.delete(RecordingFiles.camera(dir));
		check(Math.abs(ReplayTimeline.load(dir).cameraAt(0).y() - 65.62) < 0.001, "old recording fallback");

		// Simulate a crash mid-write: cut off the end of the file.
		try (RandomAccessFile file = new RandomAccessFile(RecordingFiles.movement(dir).toFile(), "rw")) {
			file.setLength(file.length() - 10);
		}
		read.clear();
		check(RecordingReader.readSamples(dir, read::add), "truncation not detected");
		check(!read.isEmpty() && read.size() < 250 && read.equals(written.subList(0, read.size())), "recovery");
		PacketLog log = new PacketLog(dir);
		for (int i = 0; i < 50; i++) {
			log.add(i, i < 20 ? PacketLog.CHUNK : PacketLog.PLAY, new byte[1000]);
		}
		log.close();
		log.awaitClose(10_000);
		PacketLog.Stats stats = PacketLog.read(dir);
		check(stats.packets() == 50 && stats.chunks() == 20 && !stats.damaged() && !log.incomplete(), "packet log");
		try (RandomAccessFile file = new RandomAccessFile(PacketLog.path(dir).toFile(), "rw")) {
			file.setLength(file.length() - 8);
		}
		check(PacketLog.read(dir).damaged(), "packet log truncation");

		testServer(root.resolve("server.rcr"));

		BodyState body = new BodyState(1, 5, true, 10f, 20f, 3f, 0.5f);
		check(BodyState.fromBytes(body.toBytes()).equals(body), "body round trip");

		UiState ui = new UiState(UiState.CHAT, true, -12.5f, 30f, "3", "héllo /gam", 4, 1.5, -2);
		check(UiState.fromBytes(ui.toBytes()).equals(ui), "ui round trip");

		testEncoder(root);

		System.out.println("Storage test passed (recovered " + read.size() + "/250 after truncation)");
	}

	/** Plays the client's part of the protocol against ReplayServer. */
	private static void testServer(Path dir) throws Exception {
		PacketLog log = new PacketLog(dir);
		log.add(0, PacketLog.CONFIGURATION, new byte[] {10});
		log.add(1, PacketLog.PLAY, new byte[] {20});
		log.add(2, PacketLog.SNAPSHOT_END, new byte[0]);
		log.add(5_000_000, PacketLog.PLAY, new byte[] {30});
		log.close();
		log.awaitClose(10_000);
		try (ReplayServer server = new ReplayServer(dir, new byte[] {2}, List.of(new byte[] {99}), List.of());
				Socket socket = new Socket("127.0.0.1", server.port())) {
			socket.setSoTimeout(3000);
			InputStream in = socket.getInputStream();
			OutputStream out = socket.getOutputStream();
			out.write(new byte[] {1, 0, 1, 0});
			check(frame(in) == 2, "login");
			out.write(new byte[] {1, 3});
			check(frame(in) == 10, "configuration");
			out.write(new byte[] {1, 3});
			check(frame(in) == 20 && frame(in) == 99, "snapshot then extras");
			socket.setSoTimeout(200);
			try {
				in.read();
				check(false, "sent a packet before its time");
			} catch (SocketTimeoutException expected) {
				server.setClock(6_000_000);
			}
			socket.setSoTimeout(3000);
			check(frame(in) == 30, "timed packet");
		}
	}

	private static int frame(InputStream in) throws IOException {
		check(in.read() == 1, "frame length");
		return in.read();
	}

	/** Runs only where FFmpeg is installed. */
	private static void testEncoder(Path root) throws Exception {
		ExportSettings settings = new ExportSettings();
		settings.width = 320;
		settings.height = 240;
		settings.encoder = "auto"; // must fall back where there is no Quick Sync
		Path video = root.resolve("exports").resolve("test.mp4");
		FFmpegExporter encoder;
		try {
			encoder = new FFmpegExporter(settings, video, 160, 120);
		} catch (IOException e) {
			System.out.println("FFmpeg not found, encoder test skipped");
			return;
		}
		int[] frame = new int[160 * 120];
		for (int i = 0; i < 30; i++) {
			while (!encoder.ready()) {
				Thread.sleep(5);
			}
			encoder.add(frame.clone());
		}
		check(encoder.finish().startsWith("Saved") && Files.size(video) > 0, "encode");
		System.out.println("Encoder test passed");
	}

	private static void check(boolean ok, String message) {
		if (!ok) {
			throw new AssertionError(message);
		}
	}
}
