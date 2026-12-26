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
	private static final int QUEUE_CAPACITY = 6000; // over 40 seconds of backlog

	private final Path directory;
	private final RecordingMetadata metadata;
	private final Consumer<IOException> onClosed;
	private final BlockingQueue<Sample> queue = new ArrayBlockingQueue<>(QUEUE_CAPACITY);
	private final AtomicLong dropped = new AtomicLong();
	private final Thread thread;
	private volatile boolean closing;
	private volatile boolean failed;

	// Used only by the writer thread.
	private final Deflater deflater = new Deflater(Deflater.BEST_SPEED);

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
	public boolean offer(Sample sample) {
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
		Files.createDirectories(directory);
		RecordingFiles.writeMetadata(directory, metadata);
		try (Track movement = new Track(RecordingFiles.movement(directory), SAMPLES_PER_CHUNK);
				Track camera = new Track(RecordingFiles.camera(directory), SAMPLES_PER_CHUNK * 3)) {
			while (true) {
				// Read the flag before polling so a last-moment sample cannot be missed.
				boolean stopRequested = closing;
				Sample sample = queue.poll(100, TimeUnit.MILLISECONDS);
				if (sample == null) {
					if (stopRequested) {
						break;
					}
				} else if (sample instanceof PlayerSample player) {
					movement.add(player);
					metadata.samplesWritten++;
					metadata.durationMicros = player.timeMicros();
				} else {
					camera.add(sample);
				}
			}
			movement.finish();
			camera.finish();
		}
		metadata.status = "complete";
		metadata.samplesDropped = dropped.get();
		RecordingFiles.writeMetadata(directory, metadata);
	}

	/** One data file made of chunks: magic, length, CRC32, deflate(dimension, count, samples). */
	private final class Track implements AutoCloseable {
		private final FileChannel channel;
		private final int samplesPerChunk;
		private final ByteArrayOutputStream chunk = new ByteArrayOutputStream(8192);
		private final DataOutputStream out = new DataOutputStream(chunk);
		private String dimension;
		private int count;

		Track(Path file, int samplesPerChunk) throws IOException {
			this.samplesPerChunk = samplesPerChunk;
			Files.createDirectories(file.getParent());
			channel = FileChannel.open(file, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
			ByteBuffer header = ByteBuffer.allocate(8);
			header.putInt(RecordingFiles.FILE_MAGIC).putInt(RecordingMetadata.FORMAT_VERSION).flip();
			writeFully(channel, header);
		}

		void add(Sample sample) throws IOException {
			if (count > 0 && !sample.dimension().equals(dimension)) {
				flush();
			}
			dimension = sample.dimension();
			out.writeLong(sample.timeMicros());
			if (sample instanceof PlayerSample s) {
				out.writeDouble(s.x());
				out.writeDouble(s.y());
				out.writeDouble(s.z());
				out.writeFloat(s.yaw());
				out.writeFloat(s.pitch());
				out.writeFloat(s.eyeHeight());
				out.writeBoolean(s.paused());
			} else if (sample instanceof CameraSample s) {
				out.writeDouble(s.x());
				out.writeDouble(s.y());
				out.writeDouble(s.z());
				out.writeFloat(s.yaw());
				out.writeFloat(s.pitch());
				out.writeFloat(s.fov());
			}
			if (++count >= samplesPerChunk) {
				flush();
			}
		}

		private void flush() throws IOException {
			if (count == 0) {
				return;
			}
			ByteArrayOutputStream raw = new ByteArrayOutputStream(chunk.size() + 64);
			DataOutputStream head = new DataOutputStream(raw);
			head.writeUTF(dimension);
			head.writeInt(count);
			chunk.writeTo(head);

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
			count = 0;
		}

		void finish() throws IOException {
			flush();
			channel.force(false);
		}

		@Override
		public void close() throws IOException {
			channel.close();
		}
	}

	private static void writeFully(FileChannel channel, ByteBuffer buffer) throws IOException {
		while (buffer.hasRemaining()) {
			channel.write(buffer);
		}
	}
}
