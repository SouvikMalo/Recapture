package com.recapture.storage;

/** Serialized to metadata.json with Gson. Add fields freely: old readers ignore unknown ones. */
public final class RecordingMetadata {
	public static final int FORMAT_VERSION = 2;

	public int formatVersion = FORMAT_VERSION;
	public String status = "recording"; // recording | complete | failed
	public String startedAt;
	public String minecraftVersion;
	public String modVersion;
	public boolean multiplayer;
	public int windowWidth;
	public int windowHeight;
	public int guiScale; // 0 = auto
	public int fov;
	public long durationMicros;
	public long samplesWritten;
	public long samplesDropped;
	public long worldPacketsSkipped;
	public boolean worldIncomplete;
}
