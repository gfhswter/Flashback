package com.moulberry.flashback.mixin.replay_server;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.ext.ServerConfigurationPacketListenerImplExt;
import com.moulberry.flashback.ext.ServerGamePacketListenerImplExt;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.network.Connection;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.network.protocol.configuration.ConfigurationProtocols;
import net.minecraft.network.protocol.game.ServerboundConfigurationAcknowledgedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ConfigurationTask;
import net.minecraft.server.network.ServerCommonPacketListenerImpl;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import org.slf4j.Logger;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;

@Mixin(ServerGamePacketListenerImpl.class)
public abstract class MixinServerGamePacketListenerImpl extends ServerCommonPacketListenerImpl implements ServerGamePacketListenerImplExt {

    @Shadow
    public ServerPlayer player;

    @Shadow
    private boolean waitingForSwitchToConfig;

    @Shadow
    public abstract void switchToConfig();

    public MixinServerGamePacketListenerImpl(MinecraftServer minecraftServer, Connection connection, CommonListenerCookie commonListenerCookie) {
        super(minecraftServer, connection, commonListenerCookie);
    }

    @Unique
    private List<Packet<? super ClientConfigurationPacketListener>>  pendingConfigurationPackets = null;
    @Unique
    private List<ConfigurationTask> pendingTasks = null;

    @Override
    public void flashback$switchToConfigWithTasks(List<Packet<? super ClientConfigurationPacketListener>> initialPackets, List<ConfigurationTask> tasks) {
        this.switchToConfig();
        this.pendingConfigurationPackets = initialPackets;
        this.pendingTasks = tasks;
    }

    @Override
    public void flashback$changeConfigTasks(List<Packet<? super ClientConfigurationPacketListener>> initialPackets, List<ConfigurationTask> tasks) {
        if (this.pendingTasks != null) {
            this.pendingConfigurationPackets = initialPackets;
            this.pendingTasks = tasks;
        }
    }

    @Inject(method = "switchToConfig", at = @At("HEAD"))
    public void switchToConfig(CallbackInfo ci) {
        this.pendingConfigurationPackets = null;
        this.pendingTasks = null;
    }

    @Inject(method = "handleConfigurationAcknowledged", at = @At("HEAD"), cancellable = true)
    public void handleConfigurationAcknowledged(ServerboundConfigurationAcknowledgedPacket serverboundConfigurationAcknowledgedPacket, CallbackInfo ci) {
        if (this.pendingTasks != null) {
            var configurationHandler = new ServerConfigurationPacketListenerImpl(this.server, this.connection,
                this.createCookie(this.player.clientInformation()));
            ((ServerConfigurationPacketListenerImplExt)configurationHandler).flashback$startConfiguration(this.pendingConfigurationPackets, this.pendingTasks);
            this.pendingTasks = null;
            this.connection.setupInboundProtocol(ConfigurationProtocols.SERVERBOUND, configurationHandler);
            ci.cancel();
        }
    }

    /**
     * A viewer sent off to be set up for another recording is ticked until its game has answered. That tick may tell it
     * its health and experience, which can't be sent any more by then: the connection broke, and the replay ended.
     */
    @WrapWithCondition(method = "tickPlayer", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerPlayer;doTick()V"))
    private boolean tickPlayer_doTick(ServerPlayer player) {
        return !this.waitingForSwitchToConfig || !(this.server instanceof ReplayServer);
    }

    // Remove player disconnect logging in replays
    @WrapWithCondition(method = "onDisconnect", at = @At(value = "INVOKE", target = "Lorg/slf4j/Logger;info(Ljava/lang/String;Ljava/lang/Object;Ljava/lang/Object;)V", remap = false))
    public boolean onDisconnect_info(Logger instance, String s, Object o1, Object o2) {
        return !Flashback.isInReplay();
    }

}
