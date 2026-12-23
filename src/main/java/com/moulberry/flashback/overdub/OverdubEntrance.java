package com.moulberry.flashback.overdub;

import com.moulberry.flashback.packet.FlashbackActorEntrance;
import net.minecraft.util.Mth;

import java.util.function.IntFunction;

/**
 * After a jump on the timeline the client only gets to know where a character is, not how it came there: it stood with
 * its legs together, slid for some ticks until it walked, or was still on its way from where it was before the cut.
 * Its last steps are in the take. Here they are walked the way the client would have, so that it goes on in the middle
 * of a step as if nothing had been cut out.
 */
final class OverdubEntrance {

    /** Long enough for the speed of the legs and the turn of the body to have settled. */
    private static final int STEPS = 40;
    /** Further than this in one tick isn't a step. */
    private static final double TELEPORT_DISTANCE_SQR = 8 * 8;

    private OverdubEntrance() {
    }

    /** @param frames the frames of the character, null where it wasn't there */
    static FlashbackActorEntrance at(int entityId, IntFunction<OverdubTake.ActorFrame> frames, int tick) {
        Walker now = null;
        Walker before = null;
        for (int i = Math.max(0, tick - STEPS); i <= tick; i++) {
            OverdubTake.ActorFrame frame = frames.apply(i);
            if (frame == null) {
                now = null;
                continue;
            }
            if (now == null || now.distanceSqr(frame) > TELEPORT_DISTANCE_SQR) {
                now = new Walker(frame);
            }
            before = now;
            now = now.step(frame);
        }
        if (now == null) {
            return null;
        }
        return new FlashbackActorEntrance(entityId, now.x, now.y, now.z, before.x, before.y, before.z, now.yaw, now.pitch, before.yaw, before.pitch,
            now.head, before.head, now.body, before.body, now.walked, now.speed, before.speed);
    }

    /** What the client knows about a character of another player. */
    private record Walker(double x, double y, double z, float yaw, float pitch, float head, float body, float walked, float speed) {

        Walker(OverdubTake.ActorFrame frame) {
            this(frame.x(), frame.y(), frame.z(), frame.yaw(), frame.pitch(), frame.headYaw(), frame.yaw(), 0, 0);
        }

        double distanceSqr(OverdubTake.ActorFrame frame) {
            return Mth.square(frame.x() - this.x) + Mth.square(frame.y() - this.y) + Mth.square(frame.z() - this.z);
        }

        /** One client tick: a third of the way to the newest position, and the legs and the body after it. */
        Walker step(OverdubTake.ActorFrame frame) {
            double x = Mth.lerp(1 / 3.0, this.x, frame.x());
            double y = Mth.lerp(1 / 3.0, this.y, frame.y());
            double z = Mth.lerp(1 / 3.0, this.z, frame.z());
            float yaw = this.yaw + Mth.wrapDegrees(frame.yaw() - this.yaw) / 3;
            float pitch = Mth.lerp(1 / 3f, this.pitch, frame.pitch());
            float head = this.head + Mth.wrapDegrees(frame.headYaw() - this.head) / 3;

            double dx = x - this.x;
            double dz = z - this.z;
            float speed = this.speed + (Math.min((float) Math.sqrt(dx * dx + dz * dz) * 4, 1) - this.speed) * 0.4f;

            float bodyTarget = this.body;
            if (dx * dx + dz * dz > 0.0025) {
                float direction = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90;
                float off = Mth.abs(Mth.wrapDegrees(yaw) - Mth.wrapDegrees(direction));
                bodyTarget = off > 95 && off < 265 ? direction - 180 : direction;
            }
            float body = this.body + Mth.wrapDegrees(bodyTarget - this.body) * 0.3f;
            float twist = Mth.wrapDegrees(yaw - body);
            if (Math.abs(twist) > 50) {
                body += twist - Math.signum(twist) * 50;
            }
            return new Walker(x, y, z, yaw, pitch, head, body, this.walked + speed, speed);
        }

    }

}
