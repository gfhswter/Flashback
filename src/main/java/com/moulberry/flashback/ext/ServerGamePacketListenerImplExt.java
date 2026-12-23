package com.moulberry.flashback.ext;

import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.configuration.ClientConfigurationPacketListener;
import net.minecraft.server.network.ConfigurationTask;

import java.util.List;

public interface ServerGamePacketListenerImplExt {

    /** For a viewer that was already told to leave the world and hasn't done it yet. */
    void flashback$changeConfigTasks(List<Packet<? super ClientConfigurationPacketListener>> initialPackets, List<ConfigurationTask> tasks);

    void flashback$switchToConfigWithTasks(List<Packet<? super ClientConfigurationPacketListener>> initialPackets, List<ConfigurationTask> tasks);

}
