package com.moulberry.flashback.scene;

import com.mojang.authlib.GameProfile;
import io.netty.channel.ChannelFutureListener;
import io.netty.channel.embedded.EmbeddedChannel;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.OutgoingChatMessage;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.network.protocol.status.ServerStatus;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ParticleStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.stats.Stat;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.Set;

/**
 * An actor of a live scene: a player nobody plays. To everybody else it is a real player, with a skin, armor and the
 * physics of one; nobody sits at the other end of its connection, so the server moves it itself, the way
 * {@link ActorBrain} wants.
 */
public final class Actor extends ServerPlayer {
    // Server thread
    private static boolean joining;

    public final ActorBrain brain = new ActorBrain(this);
    // What the server would only tell a player's own game: a hit or an explosion threw it
    private @Nullable Vec3 push;

    private Actor(MinecraftServer server, ServerLevel level, GameProfile profile) {
        // Every layer of the skin is worn; the terrain around it is never sent anywhere
        super(server, level, profile, new ClientInformation("en_us", 2, ChatVisiblity.FULL, true, 0x7F, HumanoidArm.RIGHT, false, true,
            ParticleStatus.MINIMAL));
    }

    /** Server thread. */
    static Actor join(ServerLevel level, GameProfile profile, Vec3 position, float yaw, float pitch) {
        MinecraftServer server = level.getServer();
        Actor actor = new Actor(server, level, profile);
        actor.snapTo(position.x, position.y, position.z, yaw, pitch);
        net.minecraft.network.Connection connection = new net.minecraft.network.Connection(PacketFlow.SERVERBOUND) {
            @Override
            public void send(Packet<?> packet, @Nullable ChannelFutureListener listener, boolean flush) {
                if (packet instanceof ClientboundSetEntityMotionPacket motion && motion.id() == actor.getId()) {
                    actor.push = motion.movement();
                } else if (packet instanceof ClientboundExplodePacket explosion && explosion.playerKnockback().isPresent()) {
                    Vec3 now = actor.push != null ? actor.push : actor.getDeltaMovement();
                    actor.push = now.add(explosion.playerKnockback().get());
                }
            }
        };
        new EmbeddedChannel(connection);
        joining = true;
        try {
            server.getPlayerList().placeNewPlayer(connection, actor, CommonListenerCookie.createInitial(profile, false));
        } finally {
            joining = false;
        }
        actor.setGameMode(GameType.SURVIVAL);
        actor.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        // A world remembers players who left it; an actor always starts fresh
        actor.getInventory().clearContent();
        actor.removeAllEffects();
        actor.setHealth(actor.getMaxHealth());
        actor.getFoodData().setFoodLevel(20);
        actor.put(position, yaw, pitch);
        return actor;
    }

    /** Server thread: whether an actor is joining right now. Nobody is told about it in the chat. */
    public static boolean isJoining() {
        return joining;
    }

    /** Puts it there at once, standing still. */
    void put(Vec3 position, float yaw, float pitch) {
        this.stopRiding();
        this.teleportTo(this.level(), position.x, position.y, position.z, Set.of(), yaw, pitch, true);
        this.snapTo(position.x, position.y, position.z, yaw, pitch);
        this.setYHeadRot(yaw);
        this.setYBodyRot(yaw);
        this.setDeltaMovement(Vec3.ZERO);
        this.push = null;
        this.fallDistance = 0;
        this.setOnGround(true);
        this.level().getChunkSource().move(this);
        this.brain.placed();
    }

    /** Off the stage without a word. */
    void leave() {
        var players = this.level().getServer().getPlayerList();
        if (players.getPlayer(this.getUUID()) == this) players.remove(this);
        else if (!this.isRemoved()) this.discard();
    }

    @Override
    public void tick() {
        super.tick();
        // While the world holds still the actors do too
        if (this.isRemoved() || !this.level().tickRateManager().runsNormally()) return;
        if (this.push != null) {
            this.setDeltaMovement(this.push);
            this.push = null;
        }
        if (this.isAlive()) this.brain.tick();
        this.doTick();
        if (!this.isRemoved()) this.level().getChunkSource().move(this);
    }

    // The server moves it, unlike a player whose own game says where it is
    @Override
    public boolean isClientAuthoritative() {
        return false;
    }

    @Override
    public boolean canSimulateMovement() {
        return true;
    }

    @Override
    public Vec3 getKnownMovement() {
        return this.getDeltaMovement();
    }

    @Override
    public Vec3 getKnownSpeed() {
        return this.getDeltaMovement();
    }

    /** It never gets hungry: a hungry actor couldn't run any more. */
    @Override
    public void causeFoodExhaustion(float exhaustion) {
    }

    @Override
    public void sendChatMessage(OutgoingChatMessage message, boolean filtered, ChatType.Bound bound) {
    }

    @Override
    public void sendServerStatus(ServerStatus status) {
    }

    @Override
    public int awardRecipes(Collection<RecipeHolder<?>> recipes) {
        return 0;
    }

    @Override
    public void awardStat(Stat<?> stat, int amount) {
    }

    @Override
    public void resetStat(Stat<?> stat) {
    }
}
