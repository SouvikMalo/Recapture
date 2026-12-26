# ReCapture

Data-based gameplay recorder for Minecraft Java 1.21.11 (Fabric, client-side).
**Milestone 1:** records player position and camera, saves `.rcr` directories, reads them back.

## Verification status
- Storage writer/reader: compiled and tested (round trip, dimension change, truncated file).
- Minecraft-facing code and Gradle build: **not yet compiled or run** (the authoring sandbox
  could not reach the Fabric or Mojang servers). Fabric API signatures were checked against
  Fabric API's 1.21.11 sources. Your first `./gradlew build` is the real test.

## Toolchain
Minecraft 1.21.11, Fabric Loader 0.20.1, Fabric API 0.141.7+1.21.11, Loom 1.20-SNAPSHOT,
Gradle 9.9.4, official Mojang mappings. These match FabricMC/fabric-example-mod, branch 1.21.11.

**JDK:** Gradle runs on JDK 25 (as in the official example's CI), but the mod is compiled
with `--release 21` and runs on Java 21. The devcontainer installs it for you.

## Build (Codespaces)
1. Put these files at the root of your GitHub repository and push.
2. Create a Codespace (if one already exists, run "Rebuild Container").
3. Run:

       chmod +x gradlew
       ./gradlew build

The first build downloads Minecraft and takes several minutes. The mod is
`build/libs/recapture-0.1.0.jar` (not the `-sources` jar). Storage test only: `./gradlew storageTest`.

## Test on Windows
1. Install Fabric Loader 0.20.1 or newer for 1.21.11 with the installer from fabricmc.net.
2. Put Fabric API 0.141.7+1.21.11 and the ReCapture jar in `%APPDATA%\.minecraft\mods`.
3. Start the `fabric-loader-1.21.11` profile. Join a world.
4. Press **F9** (rebind under Controls > Key Binds > ReCapture). `● REC` appears.
5. Walk, look around, use a Nether portal, open the pause menu. Press F9 again.
6. Chat should show "Saved:" and a summary. Also try `/recapture list`, `/recapture info`.
7. Restart Minecraft, run `/recapture info` again: the data must still be there.
8. Repeat on a multiplayer server, and disconnect while recording (it should save).
9. Record, then kill Minecraft in Task Manager. `/recapture info` should show status
   `recording` with data up to about the last 5 seconds missing.

If anything fails, send the build output or `.minecraft\logs\latest.log`.

## Recording format (v1)

    recordings/<date>_<mode>.rcr/
      metadata.json          status, versions, window size, GUI scale, FOV, counts
      player/movement.bin    "RCRP", int version, then chunks

Chunk: `"CHNK", int length, int crc32, deflate(UTF dimension, int count, samples)`.
Sample: `long micros, double x,y,z, float yaw, pitch, eyeHeight, boolean paused`.
A chunk holds up to 100 samples (5 s). New data types get new files or a new format version.

## Architecture

    ReCapture            entrypoint, key, commands, HUD indicator
    recorder/            game thread: reads state, never touches disk
    storage/             no Minecraft classes: writer thread, reader, recovery
    ui/                  reads recordings on a background thread

Backpressure: bounded queue (1200 samples). When full, new samples are rejected, counted in
`samplesDropped`, and you are warned in chat. Later, essential world events must not be
dropped like this: the recording will instead be marked incomplete and stopped.

## Design decisions for later phases
- **World:** record the incoming server packets plus local-only state (own movement,
  inventory, open screens, cursor, client-side sounds and particles), and replay them through
  Minecraft's own packet handling and renderer. This works in singleplayer and multiplayer.
- **Seeking:** packets cannot be run backwards, so periodic world checkpoints are required.
- **Camera:** this milestone samples at 20 Hz. Mouse look updates every frame, so smooth
  30/60 FPS video needs per-frame camera samples (planned for Phase 2).
- **UI:** vanilla screens are rebuilt from state. Unknown modded screens may need image
  capture, which costs performance and will be optional.
- **Audio:** record sound events (id, position, volume, pitch, time) and mix at export,
  instead of capturing an audio stream while you play.
- **Fidelity limits:** particle randomness, shaders and other mods can differ on replay.
  Pixel-identical output is not promised.

## Feature status
**Implemented (needs in-game testing):** record key and commands, position/camera/timestamps,
background compressed writing, list and info.
**Partial:** recovery (reads up to the damaged point; does not repair files).
**Not implemented:** replay, world, entities, UI, audio, video export, FFmpeg settings.
