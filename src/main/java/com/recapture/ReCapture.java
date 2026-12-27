package com.recapture;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.recapture.recorder.RecordingManager;
import com.recapture.ui.ExportScreen;
import com.recapture.ui.RecordingInfo;
import com.recapture.ui.RecordingListScreen;
import com.recapture.replay.ReplaySession;
import com.recapture.replay.WorldPlayback;
import com.recapture.ui.ReplayLauncher;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.Screens;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

import java.nio.file.Path;

public final class ReCapture implements ClientModInitializer {
	public static final String MOD_ID = "recapture";

	private static RecordingManager recorderInstance;

	/** For mixins. Null until the mod has initialized. */
	public static RecordingManager recorder() {
		return recorderInstance;
	}

	@Override
	public void onInitializeClient() {
		Path root = FabricLoader.getInstance().getGameDir().resolve("recordings");
		RecordingInfo info = new RecordingInfo(root);
		RecordingManager recorder = new RecordingManager(root,
				saved -> info.showInfo(saved.getFileName().toString()));

		recorderInstance = recorder;
		WorldPlayback playback = new WorldPlayback();
		ReplayLauncher replay = new ReplayLauncher(root, recorder);

		// Rebindable in Options > Controls > Key Binds. Minecraft saves the choice.
		KeyMapping.Category category = KeyMapping.Category.register(Identifier.fromNamespaceAndPath(MOD_ID, "main"));
		KeyMapping toggle = KeyBindingHelper.registerKeyBinding(new KeyMapping(
				"key.recapture.toggle_recording", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F9, category));

		KeyMapping library = KeyBindingHelper.registerKeyBinding(new KeyMapping(
				"key.recapture.recordings", InputConstants.Type.KEYSYM, GLFW.GLFW_KEY_F10, category));

		ClientTickEvents.END_CLIENT_TICK.register(client -> {
			while (toggle.consumeClick()) {
				recorder.toggle(client);
			}
			while (library.consumeClick()) {
				replay.openList(client);
			}
			recorder.tick(client);
			replay.tick(client);
			playback.tick(client);
		});
		// DISCONNECT may fire on the network thread, so hop to the client thread.
		ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> recorder.stop(client)));
		ClientLifecycleEvents.CLIENT_STOPPING.register(client -> {
			ReplaySession.stop(client);
			recorder.shutdown(client);
		});

		// Title screen button, left of the main button column.
		ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
			if (screen instanceof TitleScreen) {
				Screens.getButtons(screen).add(Button.builder(Component.literal("ReCapture"),
						b -> client.setScreen(new RecordingListScreen(root, screen,
								name -> playback.play(root.resolve(name), screen),
								name -> client.setScreen(new ExportScreen(client.screen,
										FabricLoader.getInstance().getConfigDir().resolve("recapture-export.properties"),
										settings -> playback.export(root.resolve(name), screen, settings))))))
						.bounds(Math.max(2, width / 2 - 168), height / 4 + 48, 64, 20).build());
			}
		});

		HudElementRegistry.addLast(Identifier.fromNamespaceAndPath(MOD_ID, "status"), (graphics, delta) -> {
			if (recorder.isRecording()) {
				long s = recorder.elapsedSeconds();
				String text = String.format("● REC %02d:%02d", s / 60, s % 60);
				graphics.drawString(Minecraft.getInstance().font, text, 4, 4, 0xFFFF5555);
			}
		});

		ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> dispatcher.register(
				ClientCommandManager.literal(MOD_ID)
						.then(ClientCommandManager.literal("start").executes(c -> {
							recorder.start(c.getSource().getClient());
							return 1;
						}))
						.then(ClientCommandManager.literal("stop").executes(c -> {
							recorder.stop(c.getSource().getClient());
							return 1;
						}))
						.then(ClientCommandManager.literal("list").executes(c -> {
							info.showList();
							return 1;
						}))
						.then(ClientCommandManager.literal("replay")
								.executes(c -> {
									replay.load(null);
									return 1;
								})
								.then(ClientCommandManager.argument("name", StringArgumentType.word()).executes(c -> {
									replay.load(StringArgumentType.getString(c, "name"));
									return 1;
								})))
						.then(ClientCommandManager.literal("info")
								.executes(c -> {
									info.showInfo(null);
									return 1;
								})
								.then(ClientCommandManager.argument("name", StringArgumentType.word()).executes(c -> {
									info.showInfo(StringArgumentType.getString(c, "name"));
									return 1;
								})))));
	}
}
