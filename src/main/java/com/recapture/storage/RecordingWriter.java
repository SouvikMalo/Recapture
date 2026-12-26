package com.recapture.storage;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.zip.CRC32;
import java.util.zip.Deflater;

/**
 * Writes samples on a background thread in independently compressed, checksummed chunks.
 * No method called from the game thread touches the disk (except awaitClose, used at shutdown).
 *
 * Backpressure: the queue is bounded; when full the NEW sample is rejected, counted in
 * metadata.samplesDropped, and offer() returns false so the caller can warn the player.
 */
public final class RecordingWriter {
	static final int SAMPLES_PER_CHUNK = 100; // 5 seconds at 20 ticks per second
	private static final int QUEUE_CAPACITY = 1200; // 60 seconds of backlog

	private final Path directory;
	private final RecordingMetadata metadata;
	private final Consumer<IOException> onClosed;
	private final BlockingQueue<PlayerSample> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
	private final AtomicLong dropped = new AtomicLong();
	private final Thread thread;
	private volatile boolean closing;
	private volatile boolean failed;

	// Used only by the writer thread.
	private final ByteArrayOutputStream chunk = new ByteArrayOutputStream(8192);
	private final DataOutputStream chunkOut = new DataOutputStream(chunk);
	private final Deflater deflater = new Deflater(Deflater.BEST_SPEED);
	private String chunkDimension;
	private int chunkCount;

	/** @param onClosed runs on the writer thread; the argument is null on success. */
	public RecordingWriter(Path directory, RecordingMetadata metadata, Consumer<IOException> onClosed) {
		this.directory = directory;
		this.metadata = metadata;
		this.onClosed = onClosed;
		this.thread = new Thread(this::run, "ReCapture-Writer");
		this.thread.setDaemon(true);
		this.thread.setPriority(Thread.NORM_PRIORITY - 1);
		this.thread.start();
	}

	/** Never blocks. Call from one thread only. */
	public boolean offer(PlayerSample sample) {
		if (closing || failed) {
			return false;
		}
		if (queue.offer(sample)) {
			return true;
		}
		dropped.incrementAndGet();
		return false;
	}

	/** Requests a stop; queued samples are still written. */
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
		IOException error = null;
		try {
			writeAll();
		} catch (IOException e) {
			error = e;
		} catch (InterruptedException e) {
			error = new IOException("Writer interrupted", e);
		} catch (RuntimeException e) {
			error = new IOException("Writer crashed: " + e, e);
		} finally {
			deflater.end();
		}
		if (error != null) {
			failed = true;
			try {
				metadata.status = "failed";
				metadata.samplesDropped = dropped.get();
				RecordingFiles.writeMetadata(directory, metadata);
			} catch (IOException e) {
				error.addSuppressed(e);
			}
		}
		onClosed.accept(error);
	}

	private void writeAll() throws IOException, InterruptedException {
		Path file = RecordingFiles.movement(directory);
		Files.createDirectories(file.getParent());
		RecordingFiles.writeMetadata(directory, metadata);
		try (FileChannel channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
			ByteBuffer header = ByteBuffer.allocate(8);
			header.putInt(RecordingFiles.FILE_MAGIC).putInt(RecordingMetadata.FORMAT_VERSION).flip();
			writeFully(channel, header);

			while (true) {
				// Read the flag before polling so a last-moment sample cannot be missed.
				boolean stopRequested = closing;
				PlayerSample sample = queue.poll(100, TimeUnit.MILLISECONDS);
				if (sample == null) {
					if (stopRequested) {
						break;
					}
					continue;
				}
				if (chunkCount > 0 && !sample.dimension().equals(chunkDimension)) {
					flushChunk(channel);
				}
				append(sample);
				if (chunkCount >= SAMPLES_PER_CHUNK) {
					flushChunk(channel);
				}
			}
			flushChunk(channel);
			channel.force(false);
		}
		metadata.status = "complete";
		metadata.samplesDropped = dropped.get();
		RecordingFiles.writeMetadata(directory, metadata);
	}

	private void append(PlayerSample s) throws IOException {
		chunkDimension = s.dimension();
		chunkOut.writeLong(s.timeMicros());
		chunkOut.writeDouble(s.x());
		chunkOut.writeDouble(s.y());
		chunkOut.writeDouble(s.z());
		chunkOut.writeFloat(s.yaw());
		chunkOut.writeFloat(s.pitch());
		chunkOut.writeFloat(s.eyeHeight());
		chunkOut.writeBoolean(s.paused());
		chunkCount++;
		metadata.samplesWritten++;
		metadata.durationMicros = s.timeMicros();
	}

	/** Chunk: magic, payload length, CRC32 of payload, payload = deflate(dimension, count, samples). */
	private void flushChunk(FileChannel channel) throws IOException {
		if (chunkCount == 0) {
			return;
		}
		ByteArrayOutputStream raw = new ByteArrayOutputStream(chunk.size() + 64);
		DataOutputStream out = new DataOutputStream(raw);
		out.writeUTF(chunkDimension);
		out.writeInt(chunkCount);
		chunk.writeTo(out);

		deflater.reset();
		deflater.setInput(raw.toByteArray());
		deflater.finish();
		ByteArrayOutputStream packed = new ByteArrayOutputStream(raw.size());
		byte[] buffer = new byte[4096];
		while (!deflater.finished()) {
			packed.write(buffer, 0, deflater.deflate(buffer));
		}
		byte[] payload = packed.toByteArray();
		CRC32 crc = new CRC32();
		crc.update(payload);

		ByteBuffer frame = ByteBuffer.allocate(12 + payload.length);
		frame.putInt(RecordingFiles.CHUNK_MAGIC).putInt(payload.length).putInt((int) crc.getValue()).put(payload).flip();
		writeFully(channel, frame);
		chunk.reset();
		chunkCount = 0;
	}

	private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
		while (buffer.hasRemaining()) {
			channel.write(buffer);
		}
	}
}
