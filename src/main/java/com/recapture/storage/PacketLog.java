package com.recapture.storage;

import java.io.BufferedInputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipException;

/**
 * world/packets.bin: a deflate stream of [long micros, byte kind, int length, bytes].
 * Written on a background thread. The backlog is limited by size; world data cannot be
 * skipped safely, so on overflow or disk error the log stops and reports itself incomplete.
 */
public final class PacketLog {
	public static final byte CONFIGURATION = 0, PLAY = 1, CHUNK = 2, SNAPSHOT_END = 3;
	/** Client-only state (camera type, pose). Never sent to the game. */
	public static final byte LOCAL = 4;
	private static final long MAX_BACKLOG_BYTES = 96L << 20;
	private static final int MAX_PACKET_BYTES = 8 << 20;

	public record Entry(long micros, byte kind, byte[] data) {
	}

	public record Stats(long packets, long chunks, long bytes, boolean damaged) {
	}

	private final Path file;
	private final LinkedBlockingQueue<Entry> queue = new LinkedBlockingQueue<>();
	private final AtomicLong backlog = new AtomicLong();
	private final Thread thread;
	private volatile boolean closing;
	private volatile boolean incomplete;

	public PacketLog(Path recording) {
		this.file = path(recording);
		this.thread = new Thread(this::run, "ReCapture-World");
		this.thread.setDaemon(true);
		this.thread.start();
	}

	static Path path(Path recording) {
		return recording.resolve("world").resolve("packets.bin");
	}

	public void add(long micros, byte kind, byte[] data) {
		if (closing || incomplete) {
			return;
		}
		if (data.length > MAX_PACKET_BYTES || backlog.addAndGet(data.length) > MAX_BACKLOG_BYTES) {
			incomplete = true;
			return;
		}
		queue.add(new Entry(micros, kind, data));
	}

	public boolean incomplete() {
		return incomplete;
	}

	public void close() {
		closing = true;
	}

	public void awaitClose(long millis) {
		try {
			thread.join(millis);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}

	private void run() {
		Deflater deflater = new Deflater(Deflater.BEST_SPEED);
		try {
			Files.createDirectories(file.getParent());
			try (OutputStream raw = Files.newOutputStream(file, StandardOpenOption.CREATE_NEW);
					DataOutputStream out = new DataOutputStream(new DeflaterOutputStream(raw, deflater, 1 << 16, true))) {
				long flushed = System.nanoTime();
				while (true) {
					boolean stopRequested = closing;
					Entry entry = queue.poll(100, TimeUnit.MILLISECONDS);
					if (entry != null) {
						out.writeLong(entry.micros());
						out.writeByte(entry.kind());
						out.writeInt(entry.data().length);
						out.write(entry.data());
						backlog.addAndGet(-entry.data().length);
					} else if (stopRequested) {
						break;
					}
					if (System.nanoTime() - flushed > 3_000_000_000L) {
						out.flush(); // limits what a crash can lose
						flushed = System.nanoTime();
					}
				}
			}
		} catch (IOException | InterruptedException e) {
			incomplete = true;
			queue.clear();
		} finally {
			deflater.end();
		}
	}

	/** Reads entries one at a time. next() returns null at the end or at damaged data. */
	public static final class Cursor implements AutoCloseable {
		private final DataInputStream in;

		private Cursor(DataInputStream in) {
			this.in = in;
		}

		public Entry next() throws IOException {
			try {
				long micros = in.readLong();
				byte kind = in.readByte();
				int length = in.readInt();
				if (length < 0 || length > MAX_PACKET_BYTES) {
					return null;
				}
				byte[] data = in.readNBytes(length);
				return data.length == length ? new Entry(micros, kind, data) : null;
			} catch (EOFException | ZipException e) {
				return null;
			}
		}

		@Override
		public void close() throws IOException {
			in.close();
		}
	}

	public static Cursor open(Path recording) throws IOException {
		return new Cursor(new DataInputStream(
				new InflaterInputStream(new BufferedInputStream(Files.newInputStream(path(recording))))));
	}

	/** Returns null for recordings made before world capture existed. */
	public static Stats read(Path recording) throws IOException {
		Path file = path(recording);
		if (!Files.exists(file)) {
			return null;
		}
		long packets = 0, chunks = 0, bytes = 0;
		boolean damaged = false;
		try (DataInputStream in = new DataInputStream(
				new InflaterInputStream(new BufferedInputStream(Files.newInputStream(file))))) {
			while (true) {
				int first = in.read();
				if (first < 0) {
					break;
				}
				in.skipNBytes(7); // rest of the timestamp
				byte kind = in.readByte();
				int length = in.readInt();
				if (length < 0 || length > MAX_PACKET_BYTES) {
					damaged = true;
					break;
				}
				in.skipNBytes(length);
				if (kind == SNAPSHOT_END || kind == LOCAL) {
					continue;
				}
				packets++;
				bytes += length;
				if (kind == CHUNK) {
					chunks++;
				}
			}
		} catch (EOFException | ZipException e) {
			damaged = true;
		}
		return new Stats(packets, chunks, bytes, damaged);
	}
}
