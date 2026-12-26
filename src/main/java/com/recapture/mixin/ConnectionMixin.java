package com.recapture.mixin;

import com.recapture.recorder.PacketCapture;
import net.minecraft.network.Connection;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Connection.class)
public abstract class ConnectionMixin {
	@Inject(method = "genericsFtw", at = @At("HEAD"))
	private static void recapture$capture(Packet<?> packet, PacketListener listener, CallbackInfo ci) {
		try {
			PacketCapture.INSTANCE.onPacket(packet, listener);
		} catch (RuntimeException e) {
			// Recording must never break the connection.
			LoggerFactory.getLogger("ReCapture").error("Packet capture failed", e);
		}
	}
}
