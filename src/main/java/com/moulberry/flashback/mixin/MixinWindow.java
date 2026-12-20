package com.moulberry.flashback.mixin;

import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.platform.WindowEventHandler;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.editor.ui.ReplayUI;
import com.moulberry.flashback.ext.WindowExt;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(Window.class)
public abstract class MixinWindow implements WindowExt {

    @Shadow private int framebufferWidth;
    @Shadow private int framebufferHeight;

    @Shadow private int width;
    @Shadow private int height;

    @Shadow private int guiScale;

    @Shadow private int guiScaledWidth;

    @Shadow private int guiScaledHeight;

    @Shadow
    private int windowedWidth;

    @Shadow
    @Final
    private long handle;

    @Shadow
    public abstract int getWidth();

    @Shadow
    public abstract int getHeight();

    @Shadow
    @Final
    private WindowEventHandler eventHandler;

    @Unique
    private float calculateWidthScaleFactor() {
        return Math.max(1/8f, Math.min(8f, (float) this.framebufferWidth / this.width));
    }

    @Unique
    private float calculateHeightScaleFactor() {
        return Math.max(1/8f, Math.min(8f, (float) this.framebufferHeight / this.height));
    }

    @Unique
    private int overrideFramebufferWidth = -1;
    @Unique
    private int overrideFramebufferHeight = -1;

    @Unique
    private int previewWidth = -1;
    @Unique
    private int previewHeight = -1;
    @Unique
    private int guiScaleBeforePreview = -1;
    @Unique
    private int guiScaledWidthBeforePreview = -1;
    @Unique
    private int guiScaledHeightBeforePreview = -1;

    @Override
    public void flashback$setPreviewSize(int width, int height) {
        if (width > 0 && height > 0) {
            if (this.previewWidth == -1) {
                this.guiScaleBeforePreview = this.guiScale;
                this.guiScaledWidthBeforePreview = this.guiScaledWidth;
                this.guiScaledHeightBeforePreview = this.guiScaledHeight;
            }
            this.previewWidth = width;
            this.previewHeight = height;
            // The interface keeps its size on the picture
            this.guiScale = Math.max(1, Math.round((float) height / Math.max(1, this.guiScaledHeightBeforePreview)));
            this.guiScaledWidth = (int) Math.ceil((double) width / this.guiScale);
            this.guiScaledHeight = (int) Math.ceil((double) height / this.guiScale);
        } else if (this.previewWidth != -1) {
            this.previewWidth = -1;
            this.previewHeight = -1;
            this.guiScale = this.guiScaleBeforePreview;
            this.guiScaledWidth = this.guiScaledWidthBeforePreview;
            this.guiScaledHeight = this.guiScaledHeightBeforePreview;
        }
    }

    @Override
    public void flashback$updateScaledFramebuffer(boolean callFramebufferSizeChanged) {
        int lastWidth = this.overrideFramebufferWidth;
        int lastHeight = this.overrideFramebufferHeight;
        if (Flashback.EXPORT_JOB != null && Flashback.EXPORT_JOB.shouldChangeFramebufferSize()) {
            this.overrideFramebufferWidth = Flashback.EXPORT_JOB.getWidth();
            this.overrideFramebufferHeight = Flashback.EXPORT_JOB.getHeight();
        } else if (ReplayUI.shouldModifyViewport()) {
            this.overrideFramebufferWidth = ReplayUI.getNewGameWidth(this.calculateWidthScaleFactor());
            this.overrideFramebufferHeight = ReplayUI.getNewGameHeight(this.calculateHeightScaleFactor());
        } else {
            this.overrideFramebufferWidth = -1;
            this.overrideFramebufferHeight = -1;
        }

        if (callFramebufferSizeChanged && lastWidth != this.overrideFramebufferWidth && lastHeight != this.overrideFramebufferHeight) {
            this.eventHandler.framebufferSizeChanged();
        }
    }

    @Inject(method = "getWidth", at=@At("HEAD"), cancellable = true)
    public void getWidth(CallbackInfoReturnable<Integer> cir) {
        int width = this.previewWidth != -1 ? this.previewWidth : this.overrideFramebufferWidth;
        if (width != -1) {
            cir.setReturnValue(width);
        }
    }

    @Inject(method = "getHeight", at=@At("HEAD"), cancellable = true)
    public void getHeight(CallbackInfoReturnable<Integer> cir) {
        int height = this.previewHeight != -1 ? this.previewHeight : this.overrideFramebufferHeight;
        if (height != -1) {
            cir.setReturnValue(height);
        }
    }

    @Inject(method = "getScreenWidth", at=@At("HEAD"), cancellable = true)
    public void getScreenWidth(CallbackInfoReturnable<Integer> cir) {
        if (ReplayUI.shouldModifyViewport()) {
            cir.setReturnValue(ReplayUI.getNewGameWidth(1));
        }
    }

    @Inject(method = "getScreenHeight", at=@At("HEAD"), cancellable = true)
    public void getScreenHeight(CallbackInfoReturnable<Integer> cir) {
        if (ReplayUI.shouldModifyViewport()) {
            cir.setReturnValue(ReplayUI.getNewGameHeight(1));
        }
    }

    @Inject(method = "onResize", at=@At("HEAD"), cancellable = true)
    public void onResize(long l, int i, int j, CallbackInfo ci) {
        if (l != this.handle) {
            ci.cancel();
        }
    }

    @Inject(method = "calculateScale", at=@At("HEAD"), cancellable = true)
    public void calculateScale(int scale, boolean forceEven, CallbackInfoReturnable<Integer> cir) {
        if (Flashback.EXPORT_JOB != null && Flashback.EXPORT_JOB.shouldChangeFramebufferSize()) {
            int fbw = Flashback.EXPORT_JOB.getWidth();
            int fbh = Flashback.EXPORT_JOB.getHeight();

            int j = 1;
            while (j != scale && j < fbw && j < fbh && fbw / (j + 1) >= 320 && fbh / (j + 1) >= 240) {
                j++;
            }
            if (forceEven && j % 2 != 0) {
                j++;
            }
            cir.setReturnValue(j);
        } else if (ReplayUI.shouldModifyViewport()) {
            int fbw = ReplayUI.getNewGameWidth(this.calculateWidthScaleFactor());
            int fbh = ReplayUI.getNewGameHeight(this.calculateHeightScaleFactor());

            int j = 1;
            while (j != scale && j < fbw && j < fbh && fbw / (j + 1) >= 320 && fbh / (j + 1) >= 240) {
                j++;
            }
            if (forceEven && j % 2 != 0) {
                j++;
            }
            cir.setReturnValue(j);
        }
    }

    @Inject(method = "setGuiScale", at=@At("HEAD"), cancellable = true)
    public void setGuiScale(int scale, CallbackInfo ci) {
        if (Flashback.EXPORT_JOB != null && Flashback.EXPORT_JOB.shouldChangeFramebufferSize()) {
            int fbw = Flashback.EXPORT_JOB.getWidth();
            int fbh = Flashback.EXPORT_JOB.getHeight();

            this.guiScale = scale;
            int i = (int)((double)fbw / scale);
            this.guiScaledWidth = (double)fbw / scale > (double)i ? i + 1 : i;
            int j = (int)((double)fbh / scale);
            this.guiScaledHeight = (double)fbh / scale > (double)j ? j + 1 : j;

            ci.cancel();
        } else if (ReplayUI.shouldModifyViewport()) {
            int fbw = ReplayUI.getNewGameWidth(this.calculateWidthScaleFactor());
            int fbh = ReplayUI.getNewGameHeight(this.calculateHeightScaleFactor());

            this.guiScale = scale;
            int i = (int)((double)fbw / scale);
            this.guiScaledWidth = (double)fbw / scale > (double)i ? i + 1 : i;
            int j = (int)((double)fbh / scale);
            this.guiScaledHeight = (double)fbh / scale > (double)j ? j + 1 : j;

            ci.cancel();
        }
    }

}
