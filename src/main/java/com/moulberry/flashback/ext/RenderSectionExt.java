package com.moulberry.flashback.ext;

public interface RenderSectionExt {

    /** Whether a background thread still works on what this part of the world looks like now. */
    boolean flashback$isBeingBuilt();
}
