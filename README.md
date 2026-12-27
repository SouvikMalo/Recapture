# ReCapture

Data-based gameplay recorder for Minecraft Java 1.21.11 (Fabric, client-side).
**Phase 2:** records movement and per-frame camera/FOV, and replays the camera in singleplayer.

## Verification status
- Storage and timeline: compiled and tested without Minecraft.
- Phase 1 game code: built and ran on the developer's PC.
- Phase 2 replay: tested on the developer's PC.
- **0.3.0 (title button, automatic spectator): tested on the developer's PC.
- **0.4.0 (world capture): tested on the developer's PC.
- **0.5.0 (world playback): not yet compiled or run.**

## Replay
Open the world you recorded in and press **F10** or run `/recapture replay`. No cheats needed:
ReCapture switches you to spectator and restores your game mode afterwards. If the game crashes during
replay you may be left in spectator, so test on a backed-up world. The title screen has a ReCapture
button that lists recordings and shows their details. Space play/pause, Left/Right seek 5 s, Up/Down speed (0.25x to 4x),
`,` `.` frame step, H hide controls, Esc exit. Your character is moved along the path so chunks
load, and is returned afterwards. The world is shown as it is now. Player model, hand, HUD and
entities are not replayed. Changing dimension pauses the replay.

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
`build/libs/recapture-0.11.2.jar` (not the `-sources` jar). Storage test only: `./gradlew storageTest`.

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

## Recording format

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
**Implemented (Phase 2 needs in-game testing):** recording, list and info, camera and FOV replay,
play/pause, seek, speed, frame step.
**Partial:** recovery (reads up to the damaged point); replay across dimensions.
**Not implemented:** world, entity, UI and audio reconstruction, video export, FFmpeg settings.

Format 2 adds `camera/frames.bin` (same chunks; `long micros, double x,y,z, float yaw,pitch,fov`).
Format 1 recordings still replay, at 20 samples per second.

## World capture (0.4.0)
`world/packets.bin` holds the server packets your client received, plus a snapshot of loaded
chunks and entities taken when recording starts.  Initial weather, scoreboards, boss bars and inventory are not in the
snapshot. Recordings include chat and player names: think before sharing them.

## World playback (0.5.0, experimental)
Title screen > ReCapture > pick > Play. A server bound to 127.0.0.1 feeds the recorded packets to
the game. Forward only: play, pause and speed, no seeking. Esc leaves (via the game's disconnect
screen). Make new recordings with 0.5.0: older ones may disconnect on chat or open in the wrong
dimension.

## HUD and hand (0.6.0, tested on the developer's PC)
World playback shows the recorded hotbar, health, hunger, XP, held item, arm swings and chat.
Controls moved to the top; H hides them. Needs recordings made with 0.6.0.
Not yet: inventory and container screens, pause menu, mouse cursor, walking view bob.

## Particles and third person (0.7.0, tested on the developer's PC)
Records your own block cracks, chips and break bursts, F5 camera type and body pose. In third
person your character is drawn and the hand is hidden. Needs new recordings.

## Animation and sounds (0.8.0, tested on the developer's PC)
Records body and head angle, walk cycle and crouching each tick, and applies them every frame.
Records sounds only this client hears (placing blocks, footsteps). Not yet: walking view bob.

## Screens (0.9.0, tested on the developer's PC)
Replays the inventory, containers (chest, furnace, crafting and so on), pause menu (anything opened
from it shows as the pause menu), advancements and the F3 overlay. Slot highlight follows the
recorded mouse; no cursor is drawn. Not recorded: chat typing, recipe book and creative tab
choices, advancement tab and scrolling. F3 shows values from the replay, such as its own FPS.

## Typing and scrolling (0.10.0, tested on the developer's PC)
Chat typing, creative tab, search and scrolling, and advancement tab and scrolling are recorded 20
times a second. Fixes doubled sounds such as eating. Not recorded: recipe book, chat history scroll.

## Video export (0.11.1: 0.11.0 ran; these fixes are not yet compiled)
Needs FFmpeg for Windows (not needed to record). Title screen > ReCapture > pick > Export. Output
goes to `recordings/exports/`. Frames are rendered at fixed time steps, so slow computers give the
same video, only later. **No sound yet.** Do not minimise or resize the window while exporting; it may
look cropped. Progress is shown in the window title. Esc cancels. "auto" uses Intel Quick Sync if
FFmpeg can, otherwise libx264 limited to the chosen CPU threads.
