package com.moulberry.flashback.overdub;

import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import org.jetbrains.annotations.Nullable;

/**
 * What a clip changes about its take without recording it again.
 *
 * @param x,y,z how far everything in the take is moved, in blocks (blocks go to the nearest whole one)
 * @param scale size of the entities, 1 as recorded
 * @param calm  entities keep the pose and the rotation they began with, they only change their place
 * @param particles how many of the recorded particles there are, 1 as recorded
 * @param text  instead of the recorded one; a text that is typed letter by letter still is
 * @param color of the text (RGB), -1 as recorded
 */
public record OverdubTweak(double x, double y, double z, float scale, boolean calm, float particles, String text, int color) {
    public static final OverdubTweak NONE = new OverdubTweak(0, 0, 0, 1, false, 1, "", -1);
    public static final float MIN_SCALE = 0.1f, MAX_SCALE = 5f, MAX_PARTICLES = 3f;
    private static final String[] POSE_KEYS = {"Pose", "Rotation", OverdubRecorder.HEAD_YAW_KEY, OverdubRecorder.BODY_YAW_KEY};

    public OverdubTweak {
        if (!Double.isFinite(x)) x = 0;
        if (!Double.isFinite(y)) y = 0;
        if (!Double.isFinite(z)) z = 0;
        particles = Float.isFinite(particles) ? Math.clamp(particles, 0, MAX_PARTICLES) : 1;
        if (text == null) text = "";
        scale = Float.isFinite(scale) ? Math.clamp(scale, MIN_SCALE, MAX_SCALE) : 1;
    }

    public OverdubTweak withMove(double x, double y, double z) { return new OverdubTweak(x, y, z, this.scale, this.calm, this.particles, this.text, this.color); }
    public OverdubTweak withScale(float scale) { return new OverdubTweak(this.x, this.y, this.z, scale, this.calm, this.particles, this.text, this.color); }
    public OverdubTweak withCalm(boolean calm) { return new OverdubTweak(this.x, this.y, this.z, this.scale, calm, this.particles, this.text, this.color); }
    public OverdubTweak withParticles(float particles) { return new OverdubTweak(this.x, this.y, this.z, this.scale, this.calm, particles, this.text, this.color); }
    public OverdubTweak withText(String text) { return new OverdubTweak(this.x, this.y, this.z, this.scale, this.calm, this.particles, text, this.color); }
    public OverdubTweak withColor(int color) { return new OverdubTweak(this.x, this.y, this.z, this.scale, this.calm, this.particles, this.text, color); }

    public boolean moves() {
        return this.x != 0 || this.y != 0 || this.z != 0;
    }

    long block(long position) {
        return this.moves() ? BlockPos.of(position).offset((int) Math.round(this.x), (int) Math.round(this.y), (int) Math.round(this.z)).asLong() : position;
    }

    /** The data of an effect or a sound at its new place; null when nothing is left of it. */
    @Nullable CompoundTag effect(CompoundTag tag) {
        boolean fewer = this.particles != 1 && OverdubEffects.PARTICLES.equals(tag.getStringOr("kind", ""));
        if (fewer && this.particles == 0) return null;
        if (!this.moves() && !fewer) return tag;
        CompoundTag moved = tag.copy();
        // A count of 0 is a single particle with a direction
        int count = tag.getIntOr("count", 0);
        if (fewer && count > 0) moved.putInt("count", Math.max(1, Math.round(count * this.particles)));
        if (!this.moves()) return moved;
        if (tag.contains("x")) {
            moved.putDouble("x", tag.getDoubleOr("x", 0) + this.x);
            moved.putDouble("y", tag.getDoubleOr("y", 0) + this.y);
            moved.putDouble("z", tag.getDoubleOr("z", 0) + this.z);
        }
        if (tag.contains("pos")) moved.putLong("pos", this.block(tag.getLongOr("pos", 0)));
        return moved;
    }

    OverdubTake.ActorFrame actor(OverdubTake.ActorFrame actor) {
        if (!this.moves()) return actor;
        return new OverdubTake.ActorFrame(actor.x() + this.x, actor.y() + this.y, actor.z() + this.z, actor.yaw(), actor.pitch(), actor.headYaw(),
            actor.pose(), actor.onGround(), actor.sprinting(), actor.crouching(), actor.swimming(), actor.fallFlying(), actor.hurtTime(),
            actor.deathTime(), actor.swingTime(), actor.swinging(), actor.swingHand(), actor.usingItem(), actor.useHand(), actor.data());
    }

    /**
     * @param first the data of this entity in the first frame it was in
     * @param last  and in the last one
     */
    CompoundTag entity(CompoundTag data, @Nullable CompoundTag first, @Nullable CompoundTag last) {
        if (this.equals(NONE)) return data;
        // The take keeps its data as recorded; only what changes is replaced in the copy
        CompoundTag changed = data.copy();
        if (this.moves()) {
            ListTag pos = data.getListOrEmpty("Pos");
            if (pos.size() == 3) {
                ListTag moved = new ListTag();
                moved.add(DoubleTag.valueOf(pos.getDoubleOr(0, 0) + this.x));
                moved.add(DoubleTag.valueOf(pos.getDoubleOr(1, 0) + this.y));
                moved.add(DoubleTag.valueOf(pos.getDoubleOr(2, 0) + this.z));
                changed.put("Pos", moved);
            }
        }
        if (this.calm && first != null) {
            for (String key : POSE_KEYS) {
                Tag kept = first.get(key);
                if (kept != null) changed.put(key, kept.copy());
            }
        }
        if (this.scale != 1) scale(changed);
        if ((!this.text.isEmpty() || this.color >= 0) && data.contains("text")) text(changed, last == null ? "" : plain(last.get("text")));
        return changed;
    }

    /** The letters of a text component, without its style. */
    static String plain(@Nullable Tag text) {
        if (text == null) return "";
        if (text instanceof CompoundTag component) {
            StringBuilder letters = new StringBuilder(component.getStringOr("text", ""));
            for (Tag part : component.getListOrEmpty("extra")) letters.append(plain(part));
            return letters.toString();
        }
        if (text instanceof ListTag parts) {
            StringBuilder letters = new StringBuilder();
            for (Tag part : parts) letters.append(plain(part));
            return letters.toString();
        }
        return text.asString().orElse("");
    }

    private void text(CompoundTag data, String full) {
        Tag recorded = data.get("text");
        CompoundTag component = recorded instanceof CompoundTag styled ? styled.copy() : new CompoundTag();
        String shown = plain(recorded);
        if (!this.text.isEmpty()) {
            String wanted = this.text.replace("\\n", "\n");
            if (!shown.equals(full) && !full.isEmpty()) {
                // Typed up to here: as much of the new text, with the cursor if there is one
                boolean cursor = shown.endsWith("_");
                int letters = shown.length() - (cursor ? 1 : 0);
                shown = wanted.substring(0, Math.min(wanted.length(), Math.round(letters * wanted.length() / (float) full.length()))) + (cursor ? "_" : "");
            } else if (!shown.isEmpty()) {
                shown = wanted;
            }
        }
        component.remove("extra");
        component.putString("text", shown);
        if (this.color >= 0) component.putString("color", String.format(java.util.Locale.ROOT, "#%06X", this.color & 0xFFFFFF));
        data.put("text", component);
    }

    private void scale(CompoundTag data) {
        CompoundTag transformation = data.getCompound("transformation").orElse(null);
        if (transformation != null) {
            ListTag size = transformation.getListOrEmpty("scale");
            if (size.size() != 3) return;
            ListTag scaled = new ListTag();
            for (int i = 0; i < 3; i++) scaled.add(FloatTag.valueOf(size.getFloatOr(i, 1) * this.scale));
            transformation.put("scale", scaled);
        } else if (data.contains("Health")) {
            ListTag attributes = new ListTag();
            double base = 1;
            for (Tag tag : data.getListOrEmpty("attributes")) {
                if (tag instanceof CompoundTag attribute && attribute.getStringOr("id", "").endsWith("scale")) base = attribute.getDoubleOr("base", 1);
                else attributes.add(tag);
            }
            CompoundTag attribute = new CompoundTag();
            attribute.putString("id", "minecraft:scale");
            attribute.putDouble("base", base * this.scale);
            attributes.add(attribute);
            data.put("attributes", attributes);
        }
    }
}
