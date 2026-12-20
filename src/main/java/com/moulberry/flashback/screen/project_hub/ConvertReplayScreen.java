package com.moulberry.flashback.screen.project_hub;

import com.moulberry.flashback.convert.ReplayConversion;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.network.chat.CommonComponents;
import net.minecraft.network.chat.Component;
import org.jetbrains.annotations.Nullable;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Makes copies of recordings from older versions of the game for this version, one after another, and shows how
 * far it is. The originals are only read. When it is done the caller hears which copy belongs to which original
 * and the screen it came from returns.
 */
public class ConvertReplayScreen extends Screen {

    private final List<Path> inputs;
    /** Told which copy belongs to which original; answers with the screen to show next. */
    private final Function<Map<Path, Path>, Screen> after;

    private final Map<Path, Path> converted = new LinkedHashMap<>();
    private final List<String> failures = new ArrayList<>();
    private int current = -1;
    private Path currentOutput;
    private boolean finished;
    private HubButton backButton;

    /**
     * @param inputs recordings to convert, in the order the caller wants them back
     * @param onDone gets the copy of every recording that could be converted, before {@code returnTo} shows again
     */
    public ConvertReplayScreen(Screen returnTo, List<Path> inputs, Consumer<Map<Path, Path>> onDone) {
        this(inputs, copies -> {
            onDone.accept(copies);
            return returnTo;
        });
    }

    private ConvertReplayScreen(List<Path> inputs, Function<Map<Path, Path>, Screen> after) {
        super(Component.translatable("flashback.convert_replay.converting"));
        this.inputs = List.copyOf(inputs);
        this.after = after;
    }

    /** Asks before copying one older recording into this version; {@code afterSuccess} says where to go with the copy. */
    public static void confirm(Screen returnTo, Path input, @Nullable String fromVersion, Function<Path, Screen> afterSuccess) {
        Minecraft minecraft = Minecraft.getInstance();
        Path output = ReplayConversion.defaultOutput(input);
        minecraft.gui.setScreen(new ConfirmScreen(convert -> {
            if (!convert) {
                minecraft.gui.setScreen(returnTo);
                return;
            }
            minecraft.gui.setScreen(new ConvertReplayScreen(List.of(input), copies -> {
                Path copy = copies.get(input);
                return copy == null ? returnTo : afterSuccess.apply(copy);
            }));
        }, Component.translatable("flashback.convert_replay.question", fromVersion == null ? "?" : fromVersion),
            Component.translatable("flashback.convert_replay.explanation", output.getFileName().toString()),
            Component.translatable("flashback.convert_replay.convert"), CommonComponents.GUI_CANCEL));
    }

    @Override
    protected void init() {
        this.backButton = this.addRenderableWidget(new HubButton(HubButton.Style.PRIMARY, CommonComponents.GUI_BACK, this::leave));
        int width = Math.max(90, this.font.width(this.backButton.getMessage()) + 24);
        this.backButton.place((this.width - width) / 2, this.height / 2 + 58, width, 20);
        this.backButton.visible = this.finished;
        if (this.current < 0) {
            this.next();
        }
    }

    private void next() {
        this.current += 1;
        if (this.current >= this.inputs.size()) {
            this.finished = true;
            if (this.failures.isEmpty()) {
                this.leave();
            } else if (this.backButton != null) {
                // Something went wrong: stay, so that it can be read
                this.backButton.visible = true;
            }
            return;
        }
        Path input = this.inputs.get(this.current);
        this.currentOutput = ReplayConversion.defaultOutput(input);
        Minecraft minecraft = Minecraft.getInstance();
        ReplayConversion.start(input, this.currentOutput).whenComplete((result, error) -> minecraft.execute(() -> {
            if (error != null) {
                Throwable cause = error;
                while (cause.getCause() != null && cause.getCause() != cause) {
                    cause = cause.getCause();
                }
                this.failures.add(input.getFileName() + ": " + (cause.getMessage() == null ? cause.toString() : cause.getMessage()));
            } else {
                this.converted.put(input, result.output());
            }
            this.next();
        }));
    }

    private void leave() {
        Minecraft.getInstance().gui.setScreen(this.after.apply(this.converted));
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fillGradient(0, 0, this.width, this.height, HubStyle.BACKGROUND_TOP, HubStyle.BACKGROUND_BOTTOM);
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
        int panelWidth = Math.min(360, this.width - 40);
        int x = (this.width - panelWidth) / 2;
        int y = this.height / 2 - 40;

        if (this.finished) {
            graphics.text(this.font, I18n.get("flashback.convert_replay.failed"), x, y, HubStyle.ERROR, false);
            int line = y + 16;
            for (String failure : this.failures) {
                for (var part : this.font.split(Component.literal(failure), panelWidth)) {
                    if (line > this.height / 2 + 46) {
                        break;
                    }
                    graphics.text(this.font, part, x, line, HubStyle.MUTED, false);
                    line += this.font.lineHeight + 1;
                }
            }
            return;
        }

        int index = Math.min(this.current, this.inputs.size() - 1);
        String heading = I18n.get("flashback.convert_replay.converting");
        if (this.inputs.size() > 1) {
            heading += "  " + I18n.get("flashback.convert_replay.count", index + 1, this.inputs.size());
        }
        graphics.text(this.font, heading, x, y, HubStyle.TEXT, false);
        if (index >= 0) {
            String name = this.inputs.get(index).getFileName().toString();
            graphics.text(this.font, HubStyle.fit(this.font, name, panelWidth), x, y + 14, HubStyle.MUTED, false);
        }

        float progress = Math.clamp(ReplayConversion.progress(), 0f, 1f);
        int barY = y + 32;
        graphics.fill(x, barY, x + panelWidth, barY + 6, 0xFF0B0C10);
        HubStyle.border(graphics, x, barY, panelWidth, 6, HubStyle.LINE);
        graphics.fill(x + 1, barY + 1, x + 1 + Math.round((panelWidth - 2) * progress), barY + 5, HubStyle.ACCENT);
        graphics.text(this.font, Math.round(progress * 100f) + "%", x, barY + 12, HubStyle.MUTED, false);
        graphics.text(this.font, HubStyle.fit(this.font, I18n.get("flashback.convert_replay.keeps_original"), panelWidth),
            x, barY + 26, HubStyle.FAINT, false);
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

}
