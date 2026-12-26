package com.recapture.replay;

import com.mojang.authlib.GameProfile;
import com.recapture.storage.PacketLog;
import com.recapture.storage.PlayerSample;
import com.recapture.ui.ReplayScreen;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DeathScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.network.protocol.login.ClientboundLoginFinishedPacket;
import net.minecraft.network.protocol.login.LoginProtocols;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.phys.Vec3;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/** Plays a recorded world from the title screen. Client thread only. */
public final class WorldPlayback {
	private CompletableFuture<ReplayTimeline> loading;
	private Path recording;
	private Screen parent;
	private ReplayTimeline timeline;
	private ReplayServer server;
	private ReplayScreen controls;

	public void play(Path directory, Screen back) {
		quit();
		recording = directory;
		parent = back;
		loading = CompletableFuture.supplyAsync(() -> {
			try {
				if (PacketLog.read(directory) == null) {
					throw new IOException("This recording has no world data");
				}
				return ReplayTimeline.load(directory);
			} catch (IOException e) {
				throw new UncheckedIOException(e);
			}
		});
	}

	public void tick(Minecraft client) {
		if (loading != null && loading.isDone()) {
			connect(client);
		}
		if (server == null) {
			return;
		}
		if (controls == null) { // joining
			if (client.screen instanceof DisconnectedScreen) {
				end(client);
			} else if (client.level != null && client.player != null && client.screen == null) {
				ReplaySession.startWorld(client, timeline);
				controls = new ReplayScreen(this::quit);
				client.setScreen(controls);
			}
			return;
		}
		ReplaySession session = ReplaySession.active();
		if (client.level == null || session == null) {
			end(client);
			return;
		}
		server.setClock(session.time());
		// Recorded packets may open a death screen or a container over the controls.
		if (client.screen == null || client.screen instanceof DeathScreen
				|| client.screen instanceof AbstractContainerScreen) {
			client.setScreen(controls);
		}
	}

	private void connect(Minecraft client) {
		CompletableFuture<ReplayTimeline> done = loading;
		loading = null;
		if (client.level != null) {
			return;
		}
		try {
			timeline = done.join();
			PlayerSample first = timeline.playerAt(0);
			GameProfile profile = new GameProfile(client.getUser().getProfileId(), client.getUser().getName());
			byte[] login = encode(LoginProtocols.CLIENTBOUND.codec(), new ClientboundLoginFinishedPacket(profile));

			Object game = GameProtocols.CLIENTBOUND_TEMPLATE
					.bind(RegistryFriendlyByteBuf.decorator(RegistryAccess.EMPTY)).codec();
			byte[] spectator = encode(game,
					new ClientboundGameEventPacket(ClientboundGameEventPacket.CHANGE_GAME_MODE, 3));
			byte[] chunksStart = encode(game,
					new ClientboundGameEventPacket(ClientboundGameEventPacket.LEVEL_CHUNKS_LOAD_START, 0));
			byte[] position = encode(game, new ClientboundPlayerPositionPacket(1,
					new PositionMoveRotation(new Vec3(first.x(), first.y(), first.z()), Vec3.ZERO,
							first.yaw(), first.pitch()), Set.of()));
			byte[] keepAlive = encode(game, new ClientboundKeepAlivePacket(1L));

			server = new ReplayServer(recording, login, List.of(spectator, chunksStart, position),
					List.of(keepAlive, spectator));
			String address = "127.0.0.1:" + server.port();
			ConnectScreen.startConnecting(parent, client, ServerAddress.parseString(address),
					new ServerData("ReCapture replay", address, ServerData.Type.OTHER), false, null);
		} catch (IOException | RuntimeException e) {
			LoggerFactory.getLogger("ReCapture").error("Could not start world replay", e);
			end(client);
		}
	}

	@SuppressWarnings("unchecked")
	private static byte[] encode(Object codec, Packet<?> packet) {
		ByteBuf buffer = Unpooled.buffer();
		try {
			((StreamCodec<ByteBuf, Packet<?>>) codec).encode(buffer, packet);
			byte[] bytes = new byte[buffer.readableBytes()];
			buffer.readBytes(bytes);
			return bytes;
		} finally {
			buffer.release();
		}
	}

	/** Closes the connection; the game then shows its "disconnected" screen. */
	public void quit() {
		if (server != null) {
			server.close();
		}
	}

	private void end(Minecraft client) {
		quit();
		server = null;
		controls = null;
		timeline = null;
		ReplaySession.stop(client);
	}
}
