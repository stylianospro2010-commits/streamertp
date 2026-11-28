package com.example.streamertp;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;
import net.minecraft.util.Formatting;
import org.lwjgl.glfw.GLFW;

import java.util.List;

/**
 * The TP MACRO window: one row per macro with a name, a command or chat text, a timer in seconds,
 * a toggle key and an Enable button. Scroll with the mouse wheel or the ^ / v buttons.
 */
public class StreamerTpScreen extends Screen {
    private static final int ROW_H = 24;
    private static final int LIST_TOP = 62;

    private int scroll = 0;
    private int visibleRows = 1;
    private int left;
    private int panelW;
    private int nameX;
    private int cmdX;
    private int secX;
    private int keyX;

    /** Macro whose key button is waiting for a key press, or null. */
    private TpMacro listening = null;
    private boolean waitRelease = false;
    private boolean ignoreEsc = false;
    private boolean needsRebuild = false;

    public StreamerTpScreen() {
        super(Text.literal("TP Macro"));
    }

    @Override
    protected void init() {
        panelW = Math.min(this.width - 16, 440);
        left = (this.width - panelW) / 2;
        int right = left + panelW;

        // header buttons (top right)
        this.addDrawableChild(ButtonWidget.builder(Text.literal("Back"), b -> this.close())
                .dimensions(right - 46, 8, 46, 20).build());
        this.addDrawableChild(ButtonWidget.builder(Text.literal("+ New Macro").formatted(Formatting.GOLD), b -> {
            StreamerTpClient.addMacro();
            scroll = Integer.MAX_VALUE; // clamped below, jumps to the bottom
            needsRebuild = true;
        }).dimensions(right - 46 - 4 - 80, 8, 80, 20).build());

        // columns
        int nameW = 70;
        int secW = 44;
        int keyW = 62;
        int enableW = 52;
        int xW = 20;
        int gap = 4;
        int cmdW = Math.max(40, panelW - (nameW + secW + keyW + enableW + xW + gap * 5));
        nameX = left;
        cmdX = nameX + nameW + gap;
        secX = cmdX + cmdW + gap;
        keyX = secX + secW + gap;
        int enableX = keyX + keyW + gap;
        int delX = enableX + enableW + gap;

        // rows
        List<TpMacro> macros = StreamerTpClient.macros();
        int listBottom = this.height - 38;
        visibleRows = Math.max(1, (listBottom - LIST_TOP) / ROW_H);
        int maxScroll = Math.max(0, macros.size() - visibleRows);
        scroll = Math.max(0, Math.min(scroll, maxScroll));

        for (int i = 0; i < visibleRows && scroll + i < macros.size(); i++) {
            TpMacro m = macros.get(scroll + i);
            int y = LIST_TOP + i * ROW_H;

            TextFieldWidget nameField = new TextFieldWidget(this.textRenderer, nameX, y, nameW, 20, Text.literal("Name"));
            nameField.setMaxLength(24);
            nameField.setText(m.name);
            nameField.setChangedListener(s -> m.name = s);
            this.addDrawableChild(nameField);

            TextFieldWidget cmdField = new TextFieldWidget(this.textRenderer, cmdX, y, cmdW, 20, Text.literal("Command"));
            cmdField.setMaxLength(256);
            cmdField.setPlaceholder(Text.literal("/tpahere Name"));
            cmdField.setText(m.command);
            cmdField.setChangedListener(s -> m.command = s);
            this.addDrawableChild(cmdField);

            TextFieldWidget secField = new TextFieldWidget(this.textRenderer, secX, y, secW, 20, Text.literal("Seconds"));
            secField.setMaxLength(7);
            secField.setTextPredicate(s -> s.matches("[0-9]*\\.?[0-9]*"));
            secField.setText(StreamerTpClient.fmt(m.seconds));
            secField.setChangedListener(s -> StreamerTpClient.setSeconds(m, s));
            this.addDrawableChild(secField);

            Text keyLabel = listening == m
                    ? Text.literal("> Press <").formatted(Formatting.YELLOW)
                    : Text.literal(StreamerTpClient.keyLabel(m.keyCode, m.keyIsMouse));
            this.addDrawableChild(ButtonWidget.builder(keyLabel, b -> {
                if (listening == m) {
                    listening = null;
                } else {
                    listening = m;
                    waitRelease = true;
                }
                needsRebuild = true;
            }).dimensions(keyX, y, keyW, 20).build());

            this.addDrawableChild(ButtonWidget.builder(enableLabel(m), b -> {
                StreamerTpClient.setEnabled(this.client, m, !m.enabled);
                b.setMessage(enableLabel(m));
            }).dimensions(enableX, y, enableW, 20).build());

            this.addDrawableChild(ButtonWidget.builder(Text.literal("X").formatted(Formatting.RED), b -> {
                if (listening == m) listening = null;
                StreamerTpClient.removeMacro(m);
                needsRebuild = true;
            }).dimensions(delX, y, xW, 20).build());
        }

        // bottom row: sound switch on the left, scroll arrows on the right
        this.addDrawableChild(ButtonWidget.builder(soundLabel(), b -> {
            StreamerTpClient.toggleSound();
            b.setMessage(soundLabel());
        }).dimensions(left, this.height - 34, 90, 20).build());

        this.addDrawableChild(ButtonWidget.builder(Text.literal("^"), b -> scrollBy(-1))
                .dimensions(right - 44, this.height - 34, 20, 20).build());
        this.addDrawableChild(ButtonWidget.builder(Text.literal("v"), b -> scrollBy(1))
                .dimensions(right - 20, this.height - 34, 20, 20).build());
    }

    private static Text enableLabel(TpMacro m) {
        return m.enabled
                ? Text.literal("Disable").formatted(Formatting.RED)
                : Text.literal("Enable").formatted(Formatting.GREEN);
    }

    private static Text soundLabel() {
        return Text.literal("Sound: " + (StreamerTpClient.isSoundEnabled() ? "ON" : "OFF"));
    }

    private void scrollBy(int delta) {
        int max = Math.max(0, StreamerTpClient.macros().size() - visibleRows);
        int next = Math.max(0, Math.min(scroll + delta, max));
        if (next != scroll) {
            scroll = next;
            needsRebuild = true;
        }
    }

    // no @Override on purpose: if a Minecraft update changes the signature this just stops
    // scrolling with the wheel (the ^ / v buttons still work) instead of breaking the build
    public boolean mouseScrolled(double mouseX, double mouseY, double horizontalAmount, double verticalAmount) {
        if (verticalAmount != 0) {
            scrollBy(verticalAmount > 0 ? -1 : 1);
            return true;
        }
        return false;
    }

    /** ESC clears a key while it is listening instead of closing the window. */
    public boolean shouldCloseOnEsc() {
        return listening == null && !ignoreEsc;
    }

    /** Runs every frame: waits for the next key or mouse button while a key button is listening. */
    private void pollKeyCapture() {
        long window = GLFW.glfwGetCurrentContext();
        if (window == 0L) return;

        if (ignoreEsc && GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) != GLFW.GLFW_PRESS) {
            ignoreEsc = false;
        }
        if (listening == null) return;

        boolean leftDown = GLFW.glfwGetMouseButton(window, 0) == GLFW.GLFW_PRESS;
        if (waitRelease) {
            // the click that started listening is still held down
            if (!leftDown) waitRelease = false;
            return;
        }
        if (leftDown) { // a left click anywhere cancels
            listening = null;
            needsRebuild = true;
            return;
        }
        if (GLFW.glfwGetKey(window, GLFW.GLFW_KEY_ESCAPE) == GLFW.GLFW_PRESS) {
            listening.keyCode = -1;
            listening.keyIsMouse = false;
            ignoreEsc = true;
            finishListening();
            return;
        }
        for (int k = GLFW.GLFW_KEY_SPACE; k <= GLFW.GLFW_KEY_LAST; k++) {
            if (GLFW.glfwGetKey(window, k) == GLFW.GLFW_PRESS) {
                listening.keyCode = k;
                listening.keyIsMouse = false;
                finishListening();
                return;
            }
        }
        for (int b = 1; b <= 7; b++) { // right, middle and side buttons
            if (GLFW.glfwGetMouseButton(window, b) == GLFW.GLFW_PRESS) {
                listening.keyCode = b;
                listening.keyIsMouse = true;
                finishListening();
                return;
            }
        }
    }

    private void finishListening() {
        listening.keyWasDown = true; // so it does not toggle the instant the window closes
        listening = null;
        StreamerTpClient.save();
        needsRebuild = true;
    }

    private void drawLeft(DrawContext context, String text, int x, int y, int color) {
        context.drawCenteredTextWithShadow(this.textRenderer, Text.literal(text),
                x + this.textRenderer.getWidth(text) / 2, y, color);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        if (needsRebuild) {
            needsRebuild = false;
            this.clearAndInit();
            if (listening != null) {
                this.setFocused(null); // so Enter / Space can be captured as keys too
            }
        }
        pollKeyCapture();

        super.render(context, mouseX, mouseY, delta);

        int cx = this.width / 2;
        drawLeft(context, "TP MACRO v2", left, 9, 0xFFFFAA00);
        drawLeft(context, "Set a timer, press Enable, it sends on repeat.", left, 21, 0xFFAAAAAA);

        drawLeft(context, "Name", nameX, LIST_TOP - 11, 0xFFAAAAAA);
        drawLeft(context, "Command / text", cmdX, LIST_TOP - 11, 0xFFAAAAAA);
        drawLeft(context, "Sec", secX, LIST_TOP - 11, 0xFFAAAAAA);
        drawLeft(context, "Toggle key", keyX, LIST_TOP - 11, 0xFFAAAAAA);

        if (StreamerTpClient.macros().isEmpty()) {
            context.drawCenteredTextWithShadow(this.textRenderer,
                    Text.literal("No macros yet. Press + New Macro."), cx, LIST_TOP + 6, 0xFFAAAAAA);
        }

        context.drawCenteredTextWithShadow(this.textRenderer,
                Text.literal("Created by samouros samouridiou"), cx, this.height - 28, 0xFF888888);
        context.drawCenteredTextWithShadow(this.textRenderer,
                Text.literal("Key button: click, then press a key / mouse button (ESC = clear). Scroll for more."),
                cx, this.height - 12, 0xFF888888);
    }

    @Override
    public boolean shouldPause() {
        return false;
    }

    @Override
    public void removed() {
        StreamerTpClient.save();
        super.removed();
    }
}
