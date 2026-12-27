package com.recapture.export;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/** Pipes raw frames into FFmpeg on a background thread. No Minecraft classes. */
public final class FFmpegExporter {
	private final Path output;
	private final Path log;
	private final int pixels;
	private final Process process;
	private final BlockingQueue<int[]> queue = new ArrayBlockingQueue<>(3);
	private final Thread thread;
	private volatile boolean finishing;
	private volatile boolean failed;
	private volatile long busyNanos; // time spent handing frames to FFmpeg

	public long busyMillis() {
		return busyNanos / 1_000_000L;
	}

	public FFmpegExporter(ExportSettings s, Path output, int inputWidth, int inputHeight) throws IOException {
		this.output = output;
		this.log = output.resolveSibling(output.getFileName() + ".log");
		this.pixels = inputWidth * inputHeight;
		Files.createDirectories(output.getParent());
		// "auto" and "h264_qsv" both fall back to libx264 if the hardware encoder fails a real trial.
		boolean hardware = !s.encoder.equals("libx264") && works(s);
		List<String> command = new ArrayList<>(List.of(s.ffmpeg, "-y", "-hide_banner", "-loglevel", "warning",
				"-f", "rawvideo", "-pix_fmt", "rgba", "-s", inputWidth + "x" + inputHeight,
				"-r", Integer.toString(s.fps), "-i", "pipe:0", "-an"));
		if (inputWidth != s.width || inputHeight != s.height) {
			command.addAll(List.of("-vf", "scale=" + s.width + ":" + s.height + ":flags=bicubic"));
		}
		command.addAll(codec(s, hardware));
		command.add(output.toAbsolutePath().toString());
		process = new ProcessBuilder(command).redirectOutput(ProcessBuilder.Redirect.DISCARD)
				.redirectError(log.toFile()).start();
		thread = new Thread(this::run, "ReCapture-FFmpeg");
		thread.setDaemon(true);
		thread.start();
	}

	private static List<String> codec(ExportSettings s, boolean hardware) {
		if (hardware) { // Intel Quick Sync
			return List.of("-c:v", "h264_qsv", "-global_quality", Integer.toString(s.quality), "-pix_fmt", "nv12");
		}
		return List.of("-c:v", "libx264", "-preset", "superfast", "-crf", Integer.toString(s.quality),
				"-threads", Integer.toString(s.threads), "-pix_fmt", "yuv420p");
	}

	/** Encodes a few frames with exactly the settings the export will use. */
	private static boolean works(ExportSettings s) throws IOException {
		List<String> command = new ArrayList<>(List.of(s.ffmpeg, "-loglevel", "quiet", "-f", "lavfi", "-i",
				"color=s=" + s.width + "x" + s.height + ":r=" + s.fps + ":d=0.5"));
		command.addAll(codec(s, true));
		command.addAll(List.of("-f", "null", "-"));
		Process test = new ProcessBuilder(command)
				.redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
		try {
			if (test.waitFor(15, TimeUnit.SECONDS)) {
				return test.exitValue() == 0;
			}
			test.destroyForcibly();
			return false;
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			return false;
		}
	}

	public boolean ready() {
		return queue.remainingCapacity() > 0;
	}

	public boolean failed() {
		return failed;
	}

	/** Each int is one pixel, red in the lowest byte. Call only when ready(). */
	public void add(int[] frame) {
		if (frame.length == pixels && !queue.offer(frame)) {
			failed = true; // never drop a frame silently
		}
	}

	private void run() {
		byte[] bytes = new byte[pixels * 4];
		ByteBuffer buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
		try (OutputStream in = process.getOutputStream()) {
			while (true) {
				boolean stop = finishing;
				int[] frame = queue.poll(50, TimeUnit.MILLISECONDS);
				if (frame != null) {
					long began = System.nanoTime();
					buffer.clear();
					buffer.asIntBuffer().put(frame);
					in.write(bytes);
					busyNanos += System.nanoTime() - began;
				} else if (stop) {
					break;
				}
			}
		} catch (IOException | InterruptedException e) {
			failed = true;
		}
	}

	/** Writes remaining frames and waits for FFmpeg. Slow: call off the game thread. */
	public String finish() {
		finishing = true;
		try {
			thread.join(60_000);
			if (process.waitFor(5, TimeUnit.MINUTES) && process.exitValue() == 0 && !failed) {
				return "Saved " + output;
			}
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
		process.destroyForcibly();
		return "Export failed. See " + log;
	}

	public void cancel() {
		failed = true;
		finishing = true;
		process.destroyForcibly();
		try {
			process.waitFor(5, TimeUnit.SECONDS);
			Files.deleteIfExists(output);
		} catch (IOException e) {
			// a partial file may remain
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
		}
	}
}
