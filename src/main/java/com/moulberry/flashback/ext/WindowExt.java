package com.moulberry.flashback.ext;

public interface WindowExt {

    void flashback$updateScaledFramebuffer(boolean callFramebufferSizeChanged);

    /** While set, the window pretends to have this size, so a view of another size can be drawn. -1 ends it. */
    void flashback$setPreviewSize(int width, int height);

}
