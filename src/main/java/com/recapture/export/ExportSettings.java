package com.recapture.export;

import com.recapture.storage.RecordingMetadata;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

/** Remembered in config/recapture-export.properties. */
public final class ExportSettings {
	public String ffmpeg = "ffmpeg";
	public String encoder = "auto"; // auto, libx264, h264_qsv
	public int width = 1920;
	public int height = 1080;
	public int fps = 30;
	public int quality = 20; // lower is better
	public int threads = 2;
	/** Draw at the recorded size and let FFmpeg enlarge: much faster, slightly softer. */
	public boolean upscale = true;

	public int renderHeight(RecordingMetadata recorded) {
		return upscale && recorded.windowHeight >= 240 ? Math.min(height, recorded.windowHeight) / 2 * 2 : height;
	}

	public int renderWidth(RecordingMetadata recorded) {
		return (int) Math.round((double) width * renderHeight(recorded) / height / 2) * 2;
	}

	public static ExportSettings load(Path file) {
		ExportSettings s = new ExportSettings();
		Properties p = new Properties();
		try (Reader in = Files.newBufferedReader(file)) {
			p.load(in);
			s.ffmpeg = p.getProperty("ffmpeg", s.ffmpeg);
			s.encoder = p.getProperty("encoder", s.encoder);
			s.width = Integer.parseInt(p.getProperty("width", "1920"));
			s.height = Integer.parseInt(p.getProperty("height", "1080"));
			s.fps = Integer.parseInt(p.getProperty("fps", "30"));
			s.quality = Integer.parseInt(p.getProperty("quality", "20"));
			s.threads = Integer.parseInt(p.getProperty("threads", "2"));
			s.upscale = Boolean.parseBoolean(p.getProperty("upscale", "true"));
		} catch (IOException | IllegalArgumentException e) {
			// first use or a hand-edited mistake: keep the defaults
		}
		return s;
	}

	public void save(Path file) {
		Properties p = new Properties();
		p.setProperty("ffmpeg", ffmpeg);
		p.setProperty("encoder", encoder);
		p.setProperty("width", Integer.toString(width));
		p.setProperty("height", Integer.toString(height));
		p.setProperty("fps", Integer.toString(fps));
		p.setProperty("quality", Integer.toString(quality));
		p.setProperty("threads", Integer.toString(threads));
		p.setProperty("upscale", Boolean.toString(upscale));
		try {
			Files.createDirectories(file.getParent());
			try (Writer out = Files.newBufferedWriter(file)) {
				p.store(out, "ReCapture export");
			}
		} catch (IOException e) {
			// not being able to remember settings is harmless
		}
	}
}
