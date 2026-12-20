package com.moulberry.flashback.mixin.ui;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import com.moulberry.flashback.Flashback;
import com.moulberry.flashback.FlashbackTextComponents;
import com.moulberry.flashback.combo_options.RecordingControlsLocation;
import com.moulberry.flashback.screen.BottomTextWidget;
import com.moulberry.flashback.screen.FlashbackButton;
import it.unimi.dsi.fastutil.ints.IntAVLTreeSet;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.ints.IntList;
import it.unimi.dsi.fastutil.ints.IntSortedSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractStringWidget;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Renderable;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.layouts.GridLayout;
import net.minecraft.client.gui.layouts.LayoutElement;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.client.gui.screens.Screen;
import com.moulberry.flashback.overdub.OverdubSession;
import com.moulberry.flashback.scene.LiveScene;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

import java.util.List;
import java.util.function.IntSupplier;

@Mixin(PauseScreen.class)
public abstract class MixinPauseScreen extends Screen {

    protected MixinPauseScreen(Component component) {
        super(component);
    }

    @WrapOperation(method = "createPauseMenu", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/layouts/GridLayout;arrangeElements()V"))
    public void createPauseMenuBelow(GridLayout instance, Operation<Void> original, @Local GridLayout.RowHelper rowHelper) {
        if (LiveScene.isOpen()) {
            rowHelper.addChild(new BottomTextWidget(204, 24, Component.literal(String.valueOf(LiveScene.name())), Minecraft.getInstance().font), 2);
            rowHelper.addChild(Button.builder(Component.translatable(LiveScene.phase() == LiveScene.Phase.ROLLING ? "flashback.scene.button.hold"
                : "flashback.scene.button.action", Flashback.rewindOverdubKeyBind.getTranslatedKeyMessage()), btn -> {
                Minecraft.getInstance().gui.setScreen(null);
                LiveScene.toggle();
            }).width(204).build(), 2);
            if (LiveScene.recordedTicks() > 0) {
                rowHelper.addChild(Button.builder(Component.translatable("flashback.scene.button.retake",
                        Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage()), btn -> {
                    Minecraft.getInstance().gui.setScreen(null);
                    LiveScene.retake();
                }).width(204).build(), 2);
                rowHelper.addChild(Button.builder(Component.translatable("flashback.scene.button.finish"), btn -> {
                    Minecraft.getInstance().gui.setScreen(null);
                    LiveScene.finish();
                }).width(204).build(), 2);
            }
            rowHelper.addChild(Button.builder(Component.translatable("flashback.scene.button.cancel"), btn -> {
                if (LiveScene.recordedTicks() == 0) {
                    LiveScene.cancel();
                    return;
                }
                Minecraft.getInstance().gui.setScreen(new ConfirmScreen(value -> {
                    if (value) LiveScene.cancel();
                    else Minecraft.getInstance().gui.setScreen(new PauseScreen(true));
                }, Component.translatable("flashback.scene.cancel.title"), Component.translatable("flashback.scene.cancel.description")));
            }).width(204).build(), 2);
            original.call(instance);
            return;
        }
        if (OverdubSession.isRecording() || OverdubSession.stage() == OverdubSession.Stage.SAVE_FAILED) {
            rowHelper.addChild(new BottomTextWidget(204, 24, Component.translatable("flashback.overdub"), Minecraft.getInstance().font), 2);
            rowHelper.addChild(Button.builder(Component.translatable("flashback.overdub.finish"), btn -> {
                Minecraft.getInstance().gui.setScreen(null);
                OverdubSession.finish();
            }).width(204).build(), 2);
            if (OverdubSession.isRecording()) {
                rowHelper.addChild(Button.builder(Component.translatable("flashback.overdub.retake_now",
                        Flashback.retakeOverdubKeyBind.getTranslatedKeyMessage()), btn -> {
                    Minecraft.getInstance().gui.setScreen(null);
                    OverdubSession.retake();
                }).width(204).build(), 2);
                rowHelper.addChild(Button.builder(Component.translatable("flashback.overdub.cancel"), btn -> {
                    Minecraft.getInstance().gui.setScreen(null);
                    OverdubSession.cancel();
                }).width(204).build(), 2);
            } else {
                // The save failed: besides trying again, the take can be thrown away so the game isn't stuck here
                rowHelper.addChild(Button.builder(Component.translatable("flashback.overdub.discard"), btn ->
                    Minecraft.getInstance().gui.setScreen(OverdubSession.discardScreen(
                        () -> Minecraft.getInstance().gui.setScreen(new PauseScreen(true))))
                ).width(204).build(), 2);
            }
            original.call(instance);
            return;
        }
        var controls = Flashback.getConfig().recordingControls.controlsLocation;
        if (!Flashback.isInReplay() && controls == RecordingControlsLocation.BELOW) {
            rowHelper.addChild(new BottomTextWidget(204, 30, FlashbackTextComponents.FLASHBACK, Minecraft.getInstance().font), 2);
            if (Flashback.RECORDER == null) {
                rowHelper.addChild(Button.builder(Component.translatable("flashback.recording_controls.start"), btn -> {
                    Flashback.startRecordingReplay();
                    Minecraft.getInstance().gui.setScreen(null);
                }).width(204).build(), 2);
            } else {
                rowHelper.addChild(Button.builder(Component.translatable("flashback.recording_controls.finish"), btn -> {
                    Flashback.finishRecordingReplay();
                    Minecraft.getInstance().gui.setScreen(null);
                }).width(204).build(), 2);

                if (Flashback.RECORDER.isPaused()) {
                    rowHelper.addChild(Button.builder(Component.translatable("flashback.recording_controls.unpause"), btn -> {
                        Flashback.pauseRecordingReplay(false);
                        Minecraft.getInstance().gui.setScreen(null);
                    }).width(98).build());
                } else {
                    rowHelper.addChild(Button.builder(Component.translatable("flashback.recording_controls.pause"), btn -> {
                        Flashback.pauseRecordingReplay(true);
                        Minecraft.getInstance().gui.setScreen(null);
                    }).width(98).build());
                }

                rowHelper.addChild(Button.builder(Component.translatable("flashback.recording_controls.cancel"), btn -> {
                    Minecraft.getInstance().gui.setScreen(new ConfirmScreen(value -> {
                        if (value) {
                            Flashback.cancelRecordingReplay();
                            Minecraft.getInstance().gui.setScreen(null);
                        } else {
                            Minecraft.getInstance().gui.setScreen(new PauseScreen(true));
                        }
                    }, Component.translatable("flashback.confirm_cancel_recording"), Component.translatable("flashback.confirm_cancel_recording_description")));
                }).width(98).build());
            }
        }

        original.call(instance);
    }

    @Inject(method = "createPauseMenu", at = @At(value = "RETURN"))
    public void createPauseMenuSide(CallbackInfo ci) {
        if (OverdubSession.isBusy()) return;
        var controls = Flashback.getConfig().recordingControls.controlsLocation;
        if (Flashback.isInReplay() || (controls != RecordingControlsLocation.RIGHT && controls != RecordingControlsLocation.LEFT)) {
            return;
        }

        boolean useRight = controls == RecordingControlsLocation.RIGHT;
        int x = this.width/2;
        IntSortedSet heightSet = new IntAVLTreeSet();
        for (Renderable renderable : this.renderables) {
            if (renderable instanceof AbstractStringWidget) {
                continue;
            }
            if (renderable instanceof AbstractWidget otherWidget) {
                if (useRight) {
                    int newX = otherWidget.getRight()+4;
                    if (newX > x) {
                        x = newX;
                        heightSet.clear();
                    }
                } else {
                    int newX = otherWidget.getX()-20-4;
                    if (newX < x) {
                        x = newX;
                        heightSet.clear();
                    }
                }

                heightSet.add(otherWidget.getY());
            }
        }

        IntSupplier nextHeight = new IntSupplier() {
            private final int[] heights = heightSet.toIntArray();
            private int heightIndex = heights.length >= 4 ? 1 : 0;
            private int lastHeight = Integer.MIN_VALUE;

            @Override
            public int getAsInt() {
                if (this.heightIndex >= heights.length) {
                    if (this.lastHeight == Integer.MIN_VALUE) {
                        this.lastHeight = MixinPauseScreen.this.height / 2;
                        return this.lastHeight;
                    } else {
                        this.lastHeight += 24;
                        return this.lastHeight;
                    }
                }

                int height = this.heights[this.heightIndex];
                this.heightIndex += 1;

                if (this.lastHeight != Integer.MIN_VALUE) {
                    height = Math.max(height, this.lastHeight + 24);
                }

                this.lastHeight = height;
                return this.lastHeight;
            }
        };

        if (Flashback.RECORDER == null) {
            int y = nextHeight.getAsInt();
            this.addRenderableWidget(new FlashbackButton(x, y, 20, 20, Component.translatable("flashback.recording_controls.start"), btn -> {
                Flashback.startRecordingReplay();
                Minecraft.getInstance().gui.setScreen(null);
            }, Identifier.fromNamespaceAndPath("flashback", "icon_pixelated_start.png")).flashbackWithTooltip());
        } else {
            int y = nextHeight.getAsInt();
            this.addRenderableWidget(new FlashbackButton(x, y, 20, 20, Component.translatable("flashback.recording_controls.finish"), btn -> {
                Flashback.finishRecordingReplay();
                Minecraft.getInstance().gui.setScreen(null);
            }, Identifier.fromNamespaceAndPath("flashback", "icon_pixelated_finish.png")).flashbackWithTooltip());

            if (Flashback.RECORDER.isPaused()) {
                y = nextHeight.getAsInt();
                this.addRenderableWidget(new FlashbackButton(x, y, 20, 20, Component.translatable("flashback.recording_controls.unpause"), btn -> {
                    Flashback.pauseRecordingReplay(false);
                    Minecraft.getInstance().gui.setScreen(null);
                }, Identifier.fromNamespaceAndPath("flashback", "icon_pixelated_start.png")).flashbackWithTooltip());
            } else {
                y = nextHeight.getAsInt();
                this.addRenderableWidget(new FlashbackButton(x, y, 20, 20, Component.translatable("flashback.recording_controls.pause"), btn -> {
                    Flashback.pauseRecordingReplay(true);
                    Minecraft.getInstance().gui.setScreen(null);
                }, Identifier.fromNamespaceAndPath("flashback", "icon_pixelated_pause.png")).flashbackWithTooltip());
            }

            y = nextHeight.getAsInt();
            this.addRenderableWidget(new FlashbackButton(x, y, 20, 20, Component.translatable("flashback.recording_controls.cancel"), btn -> {
                Minecraft.getInstance().gui.setScreen(new ConfirmScreen(value -> {
                    if (value) {
                        Flashback.cancelRecordingReplay();
                        Minecraft.getInstance().gui.setScreen(null);
                    } else {
                        Minecraft.getInstance().gui.setScreen(new PauseScreen(true));
                    }
                }, Component.translatable("flashback.confirm_cancel_recording"), Component.translatable("flashback.confirm_cancel_recording_description")));
            }, Identifier.fromNamespaceAndPath("flashback", "icon_pixelated_cancel.png")).flashbackWithTooltip());
        }
    }

    @WrapOperation(method = "createPauseMenu", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/layouts/FrameLayout;alignInRectangle(Lnet/minecraft/client/gui/layouts/LayoutElement;IIIIFF)V"))
    public void createPauseMenu_alignInRectangle(LayoutElement layoutElement, int i, int j, int k, int l, float f, float g, Operation<Void> original) {
        if (!Flashback.isInReplay() && Flashback.getConfig().recordingControls.controlsLocation == RecordingControlsLocation.BELOW) {
            g += 0.05f;
        }
        original.call(layoutElement, i, j, k, l, f, g);
    }

}
