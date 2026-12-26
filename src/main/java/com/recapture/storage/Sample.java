package com.recapture.storage;

/** Anything the writer can store. */
public sealed interface Sample permits PlayerSample, CameraSample {
	long timeMicros();

	String dimension();
}
