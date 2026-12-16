package com.moulberry.flashback.combo_options;

import net.minecraft.client.resources.language.I18n;

/**
 * Flashback 3.0: what the third person spectate camera turns with.
 */
public enum SpectateFollow implements ComboOption {

    /** Turns with the entity's head (what it looks at), like the vanilla third person camera. */
    HEAD("flashback.spectate_keyframe.follow.head"),
    /** Turns with the body. Calmer for mobs, which keep turning their heads around. */
    BODY("flashback.spectate_keyframe.follow.body"),
    /** Never turns: the camera keeps its angle in the world and only moves along with the entity. */
    WORLD("flashback.spectate_keyframe.follow.world");

    private final String text;

    SpectateFollow(String text) {
        this.text = text;
    }

    @Override
    public String text() {
        return I18n.get(this.text);
    }

}
