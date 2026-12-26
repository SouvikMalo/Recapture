package com.recapture.recorder;

import com.mojang.datafixers.util.Pair;
import com.recapture.storage.PacketLog;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.PacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.GameProtocols;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.slf4j.LoggerFactory;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/**
 * Saves what the server sends to this client. All methods are synchronized: packets arrive on
 * the network thread while the starting snapshot is taken on the client thread.
 */
public final class PacketCapture {
	public static final PacketCapture INSTANCE = new PacketCapture();

	// Kept from joining, because the server sends these only once.
	private final List<Packet<?>> configuration = new ArrayList<>();
	private final List<Packet<?>> playerInfo = new ArrayList<>();
	private Packet<?> login;
	private Packet<?> respawn; // the latest one: the login dimension may be out of date
	private boolean inPlay;

	private PacketLog log;
	private long startNanos;
	private long skipped;
	private RegistryAccess codecRegistry;
	private StreamCodec<ByteBuf, Packet<?>> playCodec;

	private PacketCapture() {
	}

	/** Called for every clientbound packet before the game handles it. */
	public synchronized void onPacket(Packet<?> packet, PacketListener listener) {
		if (packet instanceof BundlePacket<?> bundle) {
			for (Packet<?> part : bundle.subPackets()) {
				onPacket(part, listener);
			}
			return;
		}
		String type = packet.getClass().getSimpleName();
		// Secrets, connection upkeep, and signed chat, which a replayed connection would reject.
		for (String unwanted : new String[] {"Cookie", "Transfer", "KeepAlive", "Ping", "Disconnect",
				"ResourcePack", "StartConfiguration", "PlayerChat", "DeleteChat"}) {
			if (type.contains(unwanted)) {
				return;
			}
		}
		if (listener instanceof ClientConfigurationPacketListener) {
			if (inPlay || configuration.size() > 2000) { // a new server or reconfiguration
				configuration.clear();
				playerInfo.clear();
				login = null;
				respawn = null;
				inPlay = false;
			}
			configuration.add(packet);
			writeConfiguration(packet);
		} else if (listener instanceof ClientPacketListener game) {
			inPlay = true;
			if (packet instanceof ClientboundLoginPacket) {
				login = packet;
				respawn = null;
			} else if (packet instanceof ClientboundRespawnPacket) {
				respawn = packet;
			} else if (packet instanceof ClientboundPlayerInfoUpdatePacket info
					&& info.actions().contains(ClientboundPlayerInfoUpdatePacket.Action.ADD_PLAYER)
					&& playerInfo.size() < 2000) {
				playerInfo.add(packet);
			}
			writePlay(packet, game.registryAccess(),
					packet instanceof ClientboundLevelChunkWithLightPacket ? PacketLog.CHUNK : PacketLog.PLAY);
		}
	}

	/** Starts logging and writes the world as the client currently has it. */
	synchronized void start(Minecraft client, Path recording, long nanos) {
		startNanos = nanos;
		skipped = 0;
		log = new PacketLog(recording);
		try {
			snapshot(client);
			log.add((System.nanoTime() - startNanos) / 1_000L, PacketLog.SNAPSHOT_END, new byte[0]);
		} catch (RuntimeException e) {
			skipped++;
			LoggerFactory.getLogger("ReCapture").error("World snapshot failed", e);
		}
	}

	private void snapshot(Minecraft client) {
		ClientLevel level = client.level;
		LocalPlayer self = client.player;
		RegistryAccess registry = client.getConnection().registryAccess();
		configuration.forEach(this::writeConfiguration);
		if (login != null) {
			writePlay(login, registry, PacketLog.PLAY);
		}
		if (respawn != null) {
			writePlay(respawn, registry, PacketLog.PLAY);
		}
		playerInfo.forEach(p -> writePlay(p, registry, PacketLog.PLAY));

		int centerX = self.getBlockX() >> 4, centerZ = self.getBlockZ() >> 4;
		writePlay(new ClientboundSetChunkCacheCenterPacket(centerX, centerZ), registry, PacketLog.PLAY);
		int radius = client.options.renderDistance().get() + 2;
		for (int x = centerX - radius; x <= centerX + radius; x++) {
			for (int z = centerZ - radius; z <= centerZ + radius; z++) {
				if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) instanceof LevelChunk chunk) {
					writePlay(new ClientboundLevelChunkWithLightPacket(chunk, level.getLightEngine(), null, null),
							registry, PacketLog.CHUNK);
				}
			}
		}

		for (Entity entity : level.entitiesForRendering()) {
			if (entity != self) {
				// The extra number in the spawn packet depends on the entity type.
				int data = 0;
				if (entity instanceof FallingBlockEntity falling) {
					data = Block.getId(falling.getBlockState());
				} else if (entity.getType() == net.minecraft.world.entity.EntityType.PAINTING
						|| entity.getType() == net.minecraft.world.entity.EntityType.ITEM_FRAME
						|| entity.getType() == net.minecraft.world.entity.EntityType.GLOW_ITEM_FRAME) {
					data = entity.getDirection().get3DDataValue(); // which way it hangs
				}
				writePlay(new ClientboundAddEntityPacket(entity.getId(), entity.getUUID(), entity.getX(), entity.getY(),
						entity.getZ(), entity.getXRot(), entity.getYRot(), entity.getType(), data,
						entity.getDeltaMovement(), entity.getYHeadRot()), registry, PacketLog.PLAY);
			}
			var values = entity.getEntityData().getNonDefaultValues();
			if (values != null && !values.isEmpty()) {
				writePlay(new ClientboundSetEntityDataPacket(entity.getId(), values), registry, PacketLog.PLAY);
			}
			if (entity instanceof LivingEntity living) {
				List<Pair<EquipmentSlot, ItemStack>> equipment = new ArrayList<>();
				for (EquipmentSlot slot : EquipmentSlot.values()) {
					ItemStack stack = living.getItemBySlot(slot);
					if (!stack.isEmpty()) {
						equipment.add(Pair.of(slot, stack.copy()));
					}
				}
				if (!equipment.isEmpty()) {
					writePlay(new ClientboundSetEquipmentPacket(entity.getId(), equipment), registry, PacketLog.PLAY);
				}
			}
		}
	}

	synchronized boolean incomplete() {
		return log != null && log.incomplete();
	}

	synchronized long skipped() {
		return skipped;
	}

	/** Returns the log so the caller can wait for it at shutdown. */
	synchronized PacketLog stop() {
		PacketLog finished = log;
		log = null;
		if (finished != null) {
			finished.close();
		}
		return finished;
	}

	@SuppressWarnings("unchecked")
	private void writeConfiguration(Packet<?> packet) {
		if (log != null) {
			encode((StreamCodec<ByteBuf, Packet<?>>) (StreamCodec<?, ?>) ConfigurationProtocols.CLIENTBOUND.codec(),
					packet, PacketLog.CONFIGURATION);
		}
	}

	@SuppressWarnings("unchecked")
	private void writePlay(Packet<?> packet, RegistryAccess registry, byte kind) {
		if (log == null) {
			return;
		}
		if (registry != codecRegistry) {
			codecRegistry = registry;
			playCodec = (StreamCodec<ByteBuf, Packet<?>>) (StreamCodec<?, ?>) GameProtocols.CLIENTBOUND_TEMPLATE
					.bind(RegistryFriendlyByteBuf.decorator(registry)).codec();
		}
		encode(playCodec, packet, kind);
	}

	private void encode(StreamCodec<ByteBuf, Packet<?>> codec, Packet<?> packet, byte kind) {
		ByteBuf buffer = Unpooled.buffer();
		try {
			codec.encode(buffer, packet);
			byte[] bytes = new byte[buffer.readableBytes()];
			buffer.readBytes(bytes);
			log.add((System.nanoTime() - startNanos) / 1_000L, kind, bytes);
		} catch (RuntimeException e) {
			skipped++; // usually another mod's custom packet
		} finally {
			buffer.release();
		}
	}
}
