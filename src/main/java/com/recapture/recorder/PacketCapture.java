package com.recapture.recorder;

import com.mojang.datafixers.util.Pair;
import com.recapture.storage.BodyState;
import com.recapture.storage.PacketLog;
import com.recapture.storage.UiState;
import com.recapture.ui.ScreenStates;
import io.netty.buffer.ByteBuf;
import io.netty.buffer.Unpooled;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.PacketListener;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.network.protocol.game.ClientboundLevelEventPacket;
import net.minecraft.network.protocol.game.ClientboundBlockDestructionPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateMobEffectPacket;
import net.minecraft.network.protocol.game.ClientboundUpdateAttributesPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerInventoryPacket;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket;
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket;
import net.minecraft.network.protocol.game.ClientboundGameEventPacket;
import net.minecraft.network.protocol.game.ClientboundAnimatePacket;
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
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.network.protocol.game.ClientboundUpdateAdvancementsPacket;
import net.minecraft.network.protocol.game.ClientboundSetCursorItemPacket;
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.advancements.AdvancementsScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.sounds.SoundSource;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.core.Holder;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.BlockPos;
import com.recapture.mixin.MultiPlayerGameModeAccessor;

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
	private final List<Packet<?>> advancements = new ArrayList<>(); // sent in full only at join
	private Packet<?> login;
	private Packet<?> respawn; // the latest one: the login dimension may be out of date
	private boolean inPlay;

	private PacketLog log;
	private long startNanos;
	private long skipped;
	private RegistryAccess codecRegistry;
	private StreamCodec<ByteBuf, Packet<?>> playCodec;

	// Last recorded values of the state that only the client knows reliably.
	private final ItemStack[] items = new ItemStack[41];
	private float health, saturation, experienceProgress;
	private int food, experienceTotal, experienceLevel, selectedSlot, gameMode, swingTime;
	private boolean swinging;
	private BlockPos miningPos;
	private boolean pauseMenu;
	private AbstractContainerMenu menu;
	private final List<ItemStack> menuItems = new ArrayList<>();
	private ItemStack carried = ItemStack.EMPTY;
	private int miningStage = -1;
	private int cameraType = -1, pose = -1;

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
				"ResourcePack", "StartConfiguration", "DeleteChat"}) {
			if (type.contains(unwanted)) {
				return;
			}
		}
		if (listener instanceof ClientConfigurationPacketListener) {
			if (inPlay || configuration.size() > 2000) { // a new server or reconfiguration
				configuration.clear();
				playerInfo.clear();
				advancements.clear();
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
			if (packet instanceof ClientboundPlayerChatPacket chat) {
				// Signed chat would be rejected on replay, so store what was displayed.
				Component content = chat.unsignedContent() != null ? chat.unsignedContent()
						: Component.literal(chat.body().content());
				packet = new ClientboundSystemChatPacket(chat.chatType().decorate(content), false);
			}
			if (packet instanceof ClientboundUpdateAdvancementsPacket && advancements.size() < 500) {
				advancements.add(packet);
			}
			writePlay(packet, game.registryAccess(),
					packet instanceof ClientboundLevelChunkWithLightPacket ? PacketLog.CHUNK : PacketLog.PLAY);
		}
	}

	/** Starts logging and writes the world as the client currently has it. */
	synchronized void start(Minecraft client, Path recording, long nanos) {
		startNanos = nanos;
		skipped = 0;
		miningPos = null;
		pauseMenu = false;
		menu = null;
		carried = ItemStack.EMPTY;
		miningStage = -1;
		cameraType = -1;
		pose = -1;
		log = new PacketLog(recording);
		try {
			snapshot(client);
			recordState(client, true);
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
		advancements.forEach(p -> writePlay(p, registry, PacketLog.PLAY));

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
				var attributes = living.getAttributes().getSyncableAttributes();
				if (!attributes.isEmpty()) {
					writePlay(new ClientboundUpdateAttributesPacket(entity.getId(), attributes), registry, PacketLog.PLAY);
				}
				for (MobEffectInstance effect : living.getActiveEffects()) {
					writePlay(new ClientboundUpdateMobEffectPacket(entity.getId(), effect, false), registry, PacketLog.PLAY);
				}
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

	/** Once per tick: records changes to the player's own HUD and hand. */
	synchronized void tick(Minecraft client) {
		if (log == null || client.player == null || client.getConnection() == null || client.gameMode == null) {
			return;
		}
		try {
			recordState(client, false);
			writeBody(client);
			recordScreen(client);
		} catch (RuntimeException e) {
			skipped++;
		}
	}

	private void recordState(Minecraft client, boolean all) {
		LocalPlayer self = client.player;
		RegistryAccess registry = client.getConnection().registryAccess();

		int mode = client.gameMode.getPlayerMode().getId();
		if (all || mode != gameMode) {
			gameMode = mode;
			writePlay(new ClientboundGameEventPacket(ClientboundGameEventPacket.CHANGE_GAME_MODE, mode),
					registry, PacketLog.PLAY);
		}
		float newHealth = self.getHealth(), newSaturation = self.getFoodData().getSaturationLevel();
		int newFood = self.getFoodData().getFoodLevel();
		if (all || newHealth != health || newFood != food || newSaturation != saturation) {
			health = newHealth;
			food = newFood;
			saturation = newSaturation;
			writePlay(new ClientboundSetHealthPacket(health, food, saturation), registry, PacketLog.PLAY);
		}
		if (all || self.experienceProgress != experienceProgress || self.totalExperience != experienceTotal
				|| self.experienceLevel != experienceLevel) {
			experienceProgress = self.experienceProgress;
			experienceTotal = self.totalExperience;
			experienceLevel = self.experienceLevel;
			writePlay(new ClientboundSetExperiencePacket(experienceProgress, experienceTotal, experienceLevel),
					registry, PacketLog.PLAY);
		}
		for (int slot = 0; slot < items.length; slot++) {
			ItemStack stack = self.getInventory().getItem(slot);
			if (all || !ItemStack.matches(stack, items[slot])) {
				items[slot] = stack.copy();
				writePlay(new ClientboundSetPlayerInventoryPacket(slot, items[slot]), registry, PacketLog.PLAY);
			}
		}
		int selected = self.getInventory().getSelectedSlot();
		if (all || selected != selectedSlot) {
			selectedSlot = selected;
			writePlay(new ClientboundSetHeldSlotPacket(selected), registry, PacketLog.PLAY);
		}
		if (self.swinging && (!swinging || swingTime > self.swingTime)) {
			writePlay(new ClientboundAnimatePacket(self, self.swingingArm == InteractionHand.OFF_HAND
					? ClientboundAnimatePacket.SWING_OFF_HAND : ClientboundAnimatePacket.SWING_MAIN_HAND),
					registry, PacketLog.PLAY);
		}
		swinging = self.swinging;
		swingTime = self.swingTime;
		recordMining(client, registry);
	}

	/** Which screen is open, where the mouse is, and what moved between slots. */
	private void recordScreen(Minecraft client) {
		Screen screen = client.screen;
		// Anything opened from the pause menu is recorded as the pause menu itself.
		pauseMenu = screen != null && (pauseMenu || screen instanceof PauseScreen);
		int type = pauseMenu ? UiState.PAUSE
				: screen instanceof InventoryScreen || screen instanceof CreativeModeInventoryScreen ? UiState.INVENTORY
				: screen instanceof AdvancementsScreen ? UiState.ADVANCEMENTS
				: screen instanceof AbstractContainerScreen ? UiState.CONTAINER
				: screen instanceof ChatScreen ? UiState.CHAT : UiState.NONE;

		if (!pauseMenu && screen instanceof AbstractContainerScreen && !(screen instanceof CreativeModeInventoryScreen)) {
			recordSlots(client);
		} else {
			menu = null;
			// Creative inventory: only the item held by the mouse needs recording.
			if (screen instanceof CreativeModeInventoryScreen
					&& !ItemStack.matches(client.player.containerMenu.getCarried(), carried)) {
				carried = client.player.containerMenu.getCarried().copy();
				writePlay(new ClientboundSetCursorItemPacket(carried), client.getConnection().registryAccess(),
						PacketLog.PLAY);
			}
		}

		var window = client.getWindow();
		double x = client.mouseHandler.xpos() * window.getGuiScaledWidth() / window.getScreenWidth();
		double y = client.mouseHandler.ypos() * window.getGuiScaledHeight() / window.getScreenHeight();
		boolean inGame = screen == null;
		UiState state = ScreenStates.read(screen, type, client.debugEntries.isOverlayVisible(),
				inGame ? 0 : (float) (x - window.getGuiScaledWidth() / 2.0),
				inGame ? 0 : (float) (y - window.getGuiScaledHeight() / 2.0));
		log.add((System.nanoTime() - startNanos) / 1_000L, PacketLog.UI, state.toBytes());
	}

	/** The server does not echo the player's own clicks, so record changed slots here. */
	private void recordSlots(Minecraft client) {
		AbstractContainerMenu current = client.player.containerMenu;
		RegistryAccess registry = client.getConnection().registryAccess();
		if (current != menu) {
			menu = current;
			menuItems.clear();
			current.slots.forEach(slot -> menuItems.add(slot.getItem().copy()));
		}
		for (int i = 0; i < Math.min(menuItems.size(), current.slots.size()); i++) {
			ItemStack stack = current.slots.get(i).getItem();
			if (!ItemStack.matches(stack, menuItems.get(i))) {
				menuItems.set(i, stack.copy());
				writePlay(new ClientboundContainerSetSlotPacket(current.containerId, current.getStateId(), i,
						menuItems.get(i)), registry, PacketLog.PLAY);
			}
		}
		if (!ItemStack.matches(current.getCarried(), carried)) {
			carried = current.getCarried().copy();
			writePlay(new ClientboundSetCursorItemPacket(carried), registry, PacketLog.PLAY);
		}
	}

	/** Cracks and chips while a block is being mined. */
	private void recordMining(Minecraft client, RegistryAccess registry) {
		int id = client.player.getId();
		boolean mining = client.gameMode.isDestroying();
		BlockPos pos = mining ? ((MultiPlayerGameModeAccessor) client.gameMode).recapture$destroyPos().immutable() : null;
		int stage = mining ? client.gameMode.getDestroyStage() : -1;
		if (miningPos != null && !miningPos.equals(pos)) {
			writePlay(new ClientboundBlockDestructionPacket(id, miningPos, -1), registry, PacketLog.PLAY);
		}
		if (pos != null && (!pos.equals(miningPos) || stage != miningStage)) {
			writePlay(new ClientboundBlockDestructionPacket(id, pos, stage), registry, PacketLog.PLAY);
		}
		miningPos = pos;
		miningStage = stage;
		if (pos != null && client.hitResult instanceof BlockHitResult hit && hit.getBlockPos().equals(pos)) {
			BlockState state = client.level.getBlockState(pos);
			Vec3 at = hit.getLocation();
			if (!state.isAir()) {
				writePlay(new ClientboundLevelParticlesPacket(new BlockParticleOption(ParticleTypes.BLOCK, state),
						false, false, at.x, at.y, at.z, 0.15f, 0.15f, 0.15f, 0.05f, 2), registry, PacketLog.PLAY);
			}
		}
	}

	/** The break burst and sound for a block this player broke. */
	public synchronized void blockBroken(Minecraft client, BlockPos pos, BlockState state) {
		if (log != null && client.getConnection() != null && !state.isAir()) {
			writePlay(new ClientboundLevelEventPacket(2001, pos.immutable(), Block.getId(state), false),
					client.getConnection().registryAccess(), PacketLog.PLAY);
		}
	}

	/** Once per frame: stores a change of view or pose without waiting for the next tick. */
	synchronized void local(Minecraft client) {
		if (log == null || client.player == null) {
			return;
		}
		if (client.options.getCameraType().ordinal() != cameraType || client.player.getPose().ordinal() != pose) {
			writeBody(client);
		}
	}

	private void writeBody(Minecraft client) {
		LocalPlayer self = client.player;
		cameraType = client.options.getCameraType().ordinal();
		pose = self.getPose().ordinal();
		BodyState body = new BodyState(cameraType, pose, self.isCrouching(), self.yBodyRot, self.yHeadRot,
				self.walkAnimation.position(1), self.walkAnimation.speed(1));
		log.add((System.nanoTime() - startNanos) / 1_000L, PacketLog.LOCAL, body.toBytes());
	}

	/** A sound that only this client heard because it caused it. */
	public synchronized void sound(Holder<SoundEvent> sound, SoundSource source, double x, double y, double z,
			float volume, float pitch, long seed) {
		Minecraft client = Minecraft.getInstance();
		if (log != null && client.getConnection() != null) {
			writePlay(new ClientboundSoundPacket(sound, source, x, y, z, volume, pitch, seed),
					client.getConnection().registryAccess(), PacketLog.PLAY);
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
