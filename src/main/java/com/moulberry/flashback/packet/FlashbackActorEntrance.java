package com.moulberry.flashback.packet;

import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.mixin.overdub.WalkAnimationStateAccessor;
import com.moulberry.flashback.playback.ReplayServer;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/** How a character or an animal of a take stands in the first tick after a jump on the timeline: in the middle of its step. */
public record FlashbackActorEntrance(int entityId, double x, double y, double z, double oldX, double oldY, double oldZ,
                                     float yaw, float pitch, float oldYaw, float oldPitch, float head, float oldHead,
                                     float body, float oldBody, float walked, float speed, float oldSpeed) implements CustomPacketPayload {

    public static final Type<FlashbackActorEntrance> TYPE = new Type<>(Flashback.createIdentifier("actor_entrance"));
    public static final StreamCodec<FriendlyByteBuf, FlashbackActorEntrance> STREAM_CODEC = new StreamCodec<>() {
        @Override
        public FlashbackActorEntrance decode(FriendlyByteBuf buffer) {
            return new FlashbackActorEntrance(buffer.readVarInt(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble(),
                buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(),
                buffer.readFloat(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(), buffer.readFloat(),
                buffer.readFloat(), buffer.readFloat());
        }

        @Override
        public void encode(FriendlyByteBuf buffer, FlashbackActorEntrance value) {
            buffer.writeVarInt(value.entityId);
            buffer.writeDouble(value.x);
            buffer.writeDouble(value.y);
            buffer.writeDouble(value.z);
            buffer.writeDouble(value.oldX);
            buffer.writeDouble(value.oldY);
            buffer.writeDouble(value.oldZ);
            buffer.writeFloat(value.yaw);
            buffer.writeFloat(value.pitch);
            buffer.writeFloat(value.oldYaw);
            buffer.writeFloat(value.oldPitch);
            buffer.writeFloat(value.head);
            buffer.writeFloat(value.oldHead);
            buffer.writeFloat(value.body);
            buffer.writeFloat(value.oldBody);
            buffer.writeFloat(value.walked);
            buffer.writeFloat(value.speed);
            buffer.writeFloat(value.oldSpeed);
        }
    };

    /** After the client simulated the entity, which can only make it stand still or move to where it already should be. */
    void apply(Entity entity) {
        if (entity.isPassenger()) {
            return;
        }
        if (entity instanceof LivingEntity living) {
            WalkAnimationStateAccessor walk = (WalkAnimationStateAccessor) (Object) living.walkAnimation;
            walk.flashback$setPreviousSpeed(this.oldSpeed);
            walk.flashback$setSpeed(this.speed);
            walk.flashback$setPosition(this.walked);
        }

        ReplayServer replay = Flashback.getReplayServer();
        if (replay != null && replay.replayPaused && !Flashback.isExporting()) {
            // Someone looks at exactly this tick: the character is where the take has it, as before
            return;
        }
        entity.snapTo(this.x, this.y, this.z, this.yaw, this.pitch);
        var interpolation = entity.getInterpolation();
        if (interpolation != null) {
            interpolation.cancel();
        }
        entity.xo = entity.xOld = this.oldX;
        entity.yo = entity.yOld = this.oldY;
        entity.zo = entity.zOld = this.oldZ;
        // The frames blend from the old pose to this one, so the two may not be a whole turn apart
        entity.yRotO = this.yaw - net.minecraft.util.Mth.wrapDegrees(this.yaw - this.oldYaw);
        entity.xRotO = this.oldPitch;
        if (entity instanceof LivingEntity living) {
            living.lerpHeadSteps = 0;
            living.setYHeadRot(this.head);
            living.setYBodyRot(this.body);
            living.yHeadRotO = this.head - net.minecraft.util.Mth.wrapDegrees(this.head - this.oldHead);
            living.yBodyRotO = this.body - net.minecraft.util.Mth.wrapDegrees(this.body - this.oldBody);
        }
        takeRiders(entity);
    }

    /** Whoever sits on it was put there before it got its place. */
    private static void takeRiders(Entity vehicle) {
        for (Entity rider : vehicle.getPassengers()) {
            vehicle.positionRider(rider);
            rider.xo = rider.xOld = rider.getX() + vehicle.xo - vehicle.getX();
            rider.yo = rider.yOld = rider.getY() + vehicle.yo - vehicle.getY();
            rider.zo = rider.zOld = rider.getZ() + vehicle.zo - vehicle.getZ();
            rider.yRotO = rider.getYRot();
            if (rider instanceof LivingEntity living) {
                living.yHeadRotO = living.yHeadRot;
                living.yBodyRotO = living.yBodyRot;
            }
            takeRiders(rider);
        }
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

}
