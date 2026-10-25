package quoi.mixins;

import io.netty.channel.ChannelFutureListener;
import io.netty.channel.ChannelHandlerContext;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import quoi.api.events.core.EventDispatcher;

@Mixin(Connection.class)
public abstract class ConnectionMixin {
    // Some mods (e.g. Blade Addons' terminal splits) cancel system chat right here, before the packet is queued, and
    // print their own copy. HEAD runs before their call-site injections, so quoi still sees Hypixel's original message.
    @Inject(
            method = "channelRead0(Lio/netty/channel/ChannelHandlerContext;Lnet/minecraft/network/protocol/Packet;)V",
            at = @At("HEAD")
    )
    private void quoi$networkChat(ChannelHandlerContext context, Packet<?> packet, CallbackInfo ci) {
        if (packet instanceof ClientboundSystemChatPacket chat && ((Connection) (Object) this).getReceiving() == PacketFlow.CLIENTBOUND) {
            EventDispatcher.onNetworkChat(chat);
        }
    }

    @Inject(
            method = "send(Lnet/minecraft/network/protocol/Packet;Lio/netty/channel/ChannelFutureListener;Z)V",
            at = @At("HEAD"),
            cancellable = true
    )
    private void quoi$sendPacket(Packet<?> packet, ChannelFutureListener channelFutureListener, boolean flush, CallbackInfo ci) {
        Connection connection = (Connection) (Object) this;
        if (connection.getReceiving() != PacketFlow.CLIENTBOUND ||
                !(connection.getPacketListener() instanceof ClientPacketListener) ||
                packet instanceof ServerboundKeepAlivePacket) return;

        Minecraft minecraft = Minecraft.getInstance();
        if (!minecraft.isSameThread()) {
            minecraft.execute(() -> {
                if (connection.isConnected()) connection.send(packet, channelFutureListener, flush);
            });
            ci.cancel();
            return;
        }
        if (EventDispatcher.onPacketSent(packet)) ci.cancel();
    }
}
