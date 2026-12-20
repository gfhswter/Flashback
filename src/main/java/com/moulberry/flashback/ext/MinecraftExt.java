package com.moulberry.flashback.ext;

import com.moulberry.flashback.project.PlaybackSource;
import com.moulberry.flashback.record.FlashbackMeta;
import net.minecraft.server.WorldStem;
import net.minecraft.server.packs.repository.PackRepository;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelStorageSource;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MinecraftExt {

    /**
     * {@code project}: several recordings on one timeline, not a recording on its own.
     * {@code recordingCuts}: how each recording is cut up in the editor, in order.
     */
    record StartReplayServerInfo(UUID playbackUUID, List<PlaybackSource> sources, FlashbackMeta metadata,
                                 boolean project, List<com.moulberry.flashback.project.RecordingCuts> recordingCuts) {}

    void flashback$applyKeyframes();
    void flashback$startReplayServer(LevelStorageSource.LevelStorageAccess levelStorageAccess, PackRepository packRepository, WorldStem stem, Optional<GameRules> gameRules, StartReplayServerInfo info);
    float flashback$getLocalPlayerPartialTick(float originalPartialTick);
    boolean flashback$overridingLocalPlayerTimer();

}
