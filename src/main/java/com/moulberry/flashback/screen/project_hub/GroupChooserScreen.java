package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.screen.select_replay.NaturalOrderComparator;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ObjectSelectionList;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Picks the group of one or more projects and recordings: one click on a group moves them there, or a new group, or none.
 * Only the groups file changes; the recordings stay where they are.
 */
public class GroupChooserScreen extends Screen {

    private final Screen returnTo;
    private final ReplayGroups groups;
    private final List<String> keys;
    /** The group all of them are in, null when they are in no group or in different ones. */
    @Nullable
    private final String currentGroup;
    private final boolean anyGrouped;
    /** Saves the groups; gets the group chosen (null: none). Runs before going back. */
    private final Consumer<String> onAssigned;
    private GroupList list;

    /** {@code keys}: the projects and recordings, as {@code groups} stores them. */
    public GroupChooserScreen(Screen returnTo, Component title, ReplayGroups groups, List<String> keys, Consumer<String> onAssigned) {
        super(title);
        this.returnTo = returnTo;
        this.groups = groups;
        this.keys = List.copyOf(keys);
        this.onAssigned = onAssigned;
        String common = this.keys.isEmpty() ? null : groups.groupOf(this.keys.getFirst());
        boolean grouped = false;
        for (String key : this.keys) {
            String group = groups.groupOf(key);
            grouped |= group != null;
            if (!Objects.equals(group, common)) common = null;
        }
        this.currentGroup = common;
        this.anyGrouped = grouped;
    }

    @Override
    protected void init() {
        this.list = this.addRenderableWidget(new GroupList(this.minecraft, this.width, this.height - 96, 40, 22));

        int x = this.width / 2 - 151;
        int y = this.height - 48;
        this.addRenderableWidget(Button.builder(Component.translatable("flashback.project_hub.groups.new"), button -> this.newGroup())
            .bounds(x, y, 100, 20).build());
        Button ungroup = this.addRenderableWidget(Button.builder(Component.translatable("flashback.project_hub.groups.remove_from"),
            button -> this.assign(null)).bounds(x + 102, y, 100, 20).build());
        ungroup.active = this.anyGrouped;
        this.addRenderableWidget(Button.builder(CommonComponents.GUI_CANCEL, button -> this.onClose())
            .bounds(x + 204, y, 98, 20).build());
    }

    private void newGroup() {
        String suggestion = this.groups.uniqueName(Component.translatable("flashback.project_hub.groups.default_name").getString());
        this.minecraft.gui.setScreen(new GroupNameScreen(this, Component.translatable("flashback.project_hub.groups.new_title"), suggestion, name -> {
            if (this.groups.find(name) != null) {
                return Component.translatable("flashback.project_hub.groups.exists");
            }
            this.assign(name);
            return null;
        }));
    }

    private void assign(@Nullable String group) {
        for (String key : this.keys) {
            this.groups.assign(key, group);
        }
        this.onAssigned.accept(group == null ? null : this.groups.find(group));
        this.minecraft.gui.setScreen(this.returnTo);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float a) {
        super.extractRenderState(graphics, mouseX, mouseY, a);
        graphics.centeredText(this.font, this.title, this.width / 2, 12, 0xFFFFFFFF);
        Component hint = this.groups.isEmpty() ? Component.translatable("flashback.project_hub.groups.none_yet")
            : Component.translatable("flashback.project_hub.groups.click_to_move");
        graphics.centeredText(this.font, hint, this.width / 2, this.groups.isEmpty() ? 56 : 26, 0xFFA0A0A0);
    }

    @Override
    public void onClose() {
        this.minecraft.gui.setScreen(this.returnTo);
    }

    private class GroupList extends ObjectSelectionList<GroupList.Entry> {
        GroupList(Minecraft minecraft, int width, int height, int y, int itemHeight) {
            super(minecraft, width, height, y, itemHeight);
            List<String> names = new ArrayList<>(GroupChooserScreen.this.groups.groups());
            names.sort(NaturalOrderComparator.INSTANCE);
            for (String name : names) {
                Entry entry = new Entry(name, GroupChooserScreen.this.groups.members(name).size());
                this.addEntry(entry);
                if (name.equals(GroupChooserScreen.this.currentGroup)) {
                    super.setSelected(entry);
                }
            }
        }

        @Override
        public int getRowWidth() {
            return 240;
        }

        @Override
        public boolean keyPressed(KeyEvent keyEvent) {
            Entry selected = this.getSelected();
            if (keyEvent.isSelection() && selected != null && !selected.isCurrent()) {
                GroupChooserScreen.this.assign(selected.group);
                return true;
            }
            return super.keyPressed(keyEvent);
        }

        private class Entry extends ObjectSelectionList.Entry<Entry> {
            final String group;
            private final int count;

            Entry(String group, int count) {
                this.group = group;
                this.count = count;
            }

            boolean isCurrent() {
                return this.group.equals(GroupChooserScreen.this.currentGroup);
            }

            @Override
            public Component getNarration() {
                return Component.translatable("narrator.select", this.group);
            }

            @Override
            public void extractContent(GuiGraphicsExtractor graphics, int mouseX, int mouseY, boolean hovered, float partialTick) {
                int x = this.getContentX();
                int y = this.getContentY();
                int textY = y + (this.getContentHeight() - GroupChooserScreen.this.font.lineHeight) / 2 + 1;
                if (hovered && !this.isCurrent()) {
                    graphics.fill(x, y, x + this.getContentWidth(), y + this.getContentHeight(), 0x30FFFFFF);
                }
                graphics.fill(x, y + 1, x + 3, y + this.getContentHeight() - 1, HubStyle.groupColour(this.group));
                Component name = Component.literal(this.group).withStyle(this.isCurrent() ? ChatFormatting.BOLD : ChatFormatting.RESET);
                graphics.text(GroupChooserScreen.this.font, name, x + 8, textY, 0xFFFFFFFF, false);
                Component right = this.isCurrent() ? Component.translatable("flashback.project_hub.groups.current")
                    : Component.translatable("flashback.project_hub.groups.count", this.count);
                graphics.text(GroupChooserScreen.this.font, right, x + this.getContentWidth() - 4 - GroupChooserScreen.this.font.width(right),
                    textY, this.isCurrent() ? 0xFF77DD77 : 0xFF9A9A9A, false);
            }

            /** One click moves: choosing is all this screen is for. */
            @Override
            public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
                if (this.isCurrent()) {
                    GroupList.this.setSelected(this);
                    return true;
                }
                GroupChooserScreen.this.assign(this.group);
                return true;
            }
        }
    }
}
