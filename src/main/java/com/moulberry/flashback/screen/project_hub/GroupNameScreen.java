package com.moulberry.flashback.screen.project_hub;

import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.function.Function;

/** Asks for the name of a new group, or a new name for one. */
public class GroupNameScreen extends Screen {

    private final Screen returnTo;
    private final String initial;
    /** Gets the typed name; returns null when it was accepted, else the reason it was not. */
    private final Function<String, Component> onDone;
    private EditBox nameBox;
    private Button doneButton;
    @Nullable
    private Component error;

    public GroupNameScreen(Screen returnTo, Component title, String initial, Function<String, Component> onDone) {
        super(title);
        this.returnTo = returnTo;
        this.initial = initial;
        this.onDone = onDone;
    }

    @Override
    protected void init() {
        int x = this.width / 2 - 102;
        int y = this.height / 2 - 30;
        boolean first = this.nameBox == null;
        String value = first ? this.initial : this.nameBox.getValue();
        this.nameBox = new EditBox(this.font, x, y, 204, 20, Component.translatable("flashback.project_hub.groups.name"));
        this.nameBox.setMaxLength(ReplayGroups.MAX_NAME_LENGTH);
        this.nameBox.setValue(value);
        if (first) {
            // Typing right away replaces the name
            this.nameBox.moveCursorToEnd(false);
            this.nameBox.setHighlightPos(0);
        }
        this.nameBox.setHint(Component.translatable("flashback.project_hub.groups.name_hint"));
        this.nameBox.setResponder(text -> {
            this.error = null;
            this.updateDone();
        });
        this.addRenderableWidget(this.nameBox);

        this.doneButton = this.addRenderableWidget(Button.builder(CommonComponents.GUI_DONE, button -> this.accept())
            .bounds(x, y + 40, 100, 20).build());
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
            .bounds(x + 104, y + 40, 100, 20).build());
        this.updateDone();
        this.setInitialFocus(this.nameBox);
    }

    private void updateDone() {
        if (this.doneButton != null) {
            this.doneButton.active = ReplayGroups.cleanName(this.nameBox.getValue()) != null;
        }
    }

    private void accept() {
        String name = ReplayGroups.cleanName(this.nameBox.getValue());
        if (name == null) {
            return;
        }
        this.error = this.onDone.apply(name);
    }

    @Override
    public boolean keyPressed(KeyEvent keyEvent) {
        if (keyEvent.isConfirmation() && this.nameBox.isFocused()) {
            this.accept();
            return true;
        }
        return super.keyPressed(keyEvent);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        graphics.centeredText(this.font, this.title, this.width / 2, this.height / 2 - 52, 0xFFFFFFFF);
        if (this.error != null) {
            graphics.centeredText(this.font, this.error, this.width / 2, this.height / 2 - 4, 0xFFFF6666);
        }
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.returnTo);
    }
}
