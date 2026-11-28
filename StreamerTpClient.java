package com.example.streamertp;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandManager;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.option.KeyBinding;
import net.minecraft.client.util.InputUtil;
import net.minecraft.command.CommandSource;
import net.minecraft.entity.player.PlayerEntity;
import net.minecraft.sound.SoundEvent;
import net.minecraft.text.Text;
import net.minecraft.util.Identifier;
import org.lwjgl.glfw.GLFW;

import java.io.IOException;
import java.io.Reader;
import java.io.Writer;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * TP Macro for Minecraft 1.21.11 (Fabric, client side).
 * Each macro = a name, a command or chat text, a timer in seconds, an optional toggle key.
 * While a macro is enabled it sends its text again and again, once per timer.
 * Open the window with the "Open TP Macro window" key (default [), changeable in Controls.
 */
public class StreamerTpClient implements ClientModInitializer {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Path FILE = FabricLoader.getInstance().getConfigDir().resolve("streamertp.json");

    public static final double MIN_SECONDS = 0.5;
    public static final double MAX_SECONDS = 3600.0;

    /** Saved to config/streamertp.json */
    private static class Config {
        List<TpMacro> macros = new ArrayList<>();
        boolean soundEnabled = true;
    }

    private static Config config = new Config();
    private static KeyBinding openGuiKey;

    // arrival sound (dragon growl): you got teleported, or a name from a /tp... macro showed up near you
    private static boolean hasPrev = false;
    private static Object lastWorld = null;
    private static double prevX, prevY, prevZ;
    private static final Set<String> nearby = new HashSet<>();
    private static long lastSoundMs = 0;
    private static final SoundEvent DRAGON_SOUND =
            SoundEvent.of(Identifier.of("minecraft", "entity.ender_dragon.growl"));

    @Override
    public void onInitializeClient() {
        load();

        KeyBinding.Category category = KeyBinding.Category.create(Identifier.of("streamertp", "main"));
        openGuiKey = KeyBindingHelper.registerKeyBinding(new KeyBinding(
                "key.streamertp.open_gui",
                InputUtil.Type.KEYSYM,
                GLFW.GLFW_KEY_LEFT_BRACKET,
                category));

        ClientTickEvents.END_CLIENT_TICK.register(StreamerTpClient::tick);

        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registryAccess) ->
                dispatcher.register(ClientCommandManager.literal("tpmacro")
                        .then(ClientCommandManager.literal("list")
                                .executes(ctx -> {
                                    if (config.macros.isEmpty()) {
                                        ctx.getSource().sendFeedback(Text.literal("No macros yet. Press [ to open the window."));
                                    }
                                    for (TpMacro m : config.macros) {
                                        ctx.getSource().sendFeedback(Text.literal(
                                                (m.enabled ? "[ON]  " : "[OFF] ") + m.name + "  "
                                                        + m.command + "  every " + fmt(m.seconds) + "s"));
                                    }
                                    return 1;
                                }))
                        .then(ClientCommandManager.literal("on")
                                .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                        .suggests((ctx, b) -> CommandSource.suggestMatching(macroNames(), b))
                                        .executes(ctx -> {
                                            String n = StringArgumentType.getString(ctx, "name");
                                            TpMacro m = find(n);
                                            if (m == null) {
                                                ctx.getSource().sendFeedback(Text.literal("No macro called " + n));
                                            } else {
                                                setEnabled(MinecraftClient.getInstance(), m, true);
                                                ctx.getSource().sendFeedback(Text.literal(m.name + " is ON"));
                                            }
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("off")
                                .then(ClientCommandManager.argument("name", StringArgumentType.greedyString())
                                        .suggests((ctx, b) -> CommandSource.suggestMatching(macroNames(), b))
                                        .executes(ctx -> {
                                            String n = StringArgumentType.getString(ctx, "name");
                                            TpMacro m = find(n);
                                            if (m == null) {
                                                ctx.getSource().sendFeedback(Text.literal("No macro called " + n));
                                            } else {
                                                setEnabled(MinecraftClient.getInstance(), m, false);
                                                ctx.getSource().sendFeedback(Text.literal(m.name + " is OFF"));
                                            }
                                            return 1;
                                        })))
                        .then(ClientCommandManager.literal("stop")
                                .executes(ctx -> {
                                    for (TpMacro m : config.macros) m.enabled = false;
                                    ctx.getSource().sendFeedback(Text.literal("All macros stopped"));
                                    return 1;
                                }))));
    }

    // ---------------------------------------------------------------- tick

    private static void tick(MinecraftClient client) {
        while (openGuiKey.wasPressed()) {
            if (client.currentScreen == null && client.player != null) {
                client.setScreen(new StreamerTpScreen());
            }
        }

        if (client.player == null || client.world == null) {
            // left the world: everything switches off so nothing keeps firing by accident
            for (TpMacro m : config.macros) {
                m.enabled = false;
                m.keyWasDown = false;
            }
            hasPrev = false;
            nearby.clear();
            return;
        }

        long window = GLFW.glfwGetCurrentContext();
        long now = System.currentTimeMillis();
        boolean inGame = client.currentScreen == null; // not in chat, inventory, menus...

        // toggle keys
        for (TpMacro m : config.macros) {
            if (m.keyCode >= 0) {
                boolean down = isDown(window, m.keyCode, m.keyIsMouse);
                if (inGame && down && !m.keyWasDown) {
                    setEnabled(client, m, !m.enabled);
                }
                m.keyWasDown = down;
            } else {
                m.keyWasDown = false;
            }
        }

        // timers: at most one send per tick, the rest wait for the next tick
        boolean sent = false;
        for (TpMacro m : config.macros) {
            if (!m.enabled || sent) continue;
            if (now >= m.nextSendAt) {
                sent = send(client, m.command);
                m.nextSendAt = now + (long) (m.seconds * 1000.0);
            }
        }

        trackMotion(client);
    }

    private static boolean send(MinecraftClient client, String text) {
        if (client.player == null || client.player.networkHandler == null) return false;
        String t = text == null ? "" : text.trim();
        if (t.isEmpty()) return false;
        if (t.startsWith("/")) {
            t = t.substring(1).trim();
            if (t.isEmpty()) return false;
            client.player.networkHandler.sendChatCommand(t);
        } else {
            client.player.networkHandler.sendChatMessage(t);
        }
        return true;
    }

    // ---------------------------------------------------------------- shared with the window

    static List<TpMacro> macros() {
        return config.macros;
    }

    static List<String> macroNames() {
        List<String> names = new ArrayList<>();
        for (TpMacro m : config.macros) names.add(m.name);
        return names;
    }

    static TpMacro find(String name) {
        if (name == null) return null;
        for (TpMacro m : config.macros) {
            if (m.name != null && m.name.equalsIgnoreCase(name.trim())) return m;
        }
        return null;
    }

    static TpMacro addMacro() {
        TpMacro m = new TpMacro();
        m.name = "Macro" + (config.macros.size() + 1);
        config.macros.add(m);
        save();
        return m;
    }

    static void removeMacro(TpMacro m) {
        config.macros.remove(m);
        save();
    }

    static void setEnabled(MinecraftClient client, TpMacro m, boolean on) {
        m.enabled = on;
        m.nextSendAt = 0; // first send happens right away, then once per timer
        say(client, m.name + (on ? " ON (every " + fmt(m.seconds) + "s)" : " OFF"));
    }

    static void setSeconds(TpMacro m, String text) {
        try {
            double v = Double.parseDouble(text);
            m.seconds = Math.max(MIN_SECONDS, Math.min(MAX_SECONDS, v));
        } catch (NumberFormatException ignored) {
            // half-typed text like "" or "." keeps the last good value
        }
    }

    static String fmt(double v) {
        return new BigDecimal(Double.toString(v)).stripTrailingZeros().toPlainString();
    }

    static boolean isSoundEnabled() {
        return config.soundEnabled;
    }

    static void toggleSound() {
        config.soundEnabled = !config.soundEnabled;
        save();
        if (config.soundEnabled) {
            lastSoundMs = 0;
            playArrivalSound();
        }
    }

    // ---------------------------------------------------------------- keys

    static boolean isDown(long window, int code, boolean mouse) {
        if (code < 0 || window == 0L) return false;
        if (mouse) {
            return GLFW.glfwGetMouseButton(window, code) == GLFW.GLFW_PRESS;
        }
        return GLFW.glfwGetKey(window, code) == GLFW.GLFW_PRESS;
    }

    static String keyLabel(int code, boolean mouse) {
        if (code < 0) return "None";
        if (mouse) {
            return switch (code) {
                case 0 -> "Left Click";
                case 1 -> "Right Click";
                case 2 -> "Middle Click";
                default -> "Mouse " + (code + 1);
            };
        }
        String special = switch (code) {
            case GLFW.GLFW_KEY_SPACE -> "Space";
            case GLFW.GLFW_KEY_ENTER -> "Enter";
            case GLFW.GLFW_KEY_TAB -> "Tab";
            case GLFW.GLFW_KEY_BACKSPACE -> "Backspace";
            case GLFW.GLFW_KEY_LEFT_SHIFT -> "L-Shift";
            case GLFW.GLFW_KEY_RIGHT_SHIFT -> "R-Shift";
            case GLFW.GLFW_KEY_LEFT_CONTROL -> "L-Ctrl";
            case GLFW.GLFW_KEY_RIGHT_CONTROL -> "R-Ctrl";
            case GLFW.GLFW_KEY_LEFT_ALT -> "L-Alt";
            case GLFW.GLFW_KEY_RIGHT_ALT -> "R-Alt";
            case GLFW.GLFW_KEY_UP -> "Up";
            case GLFW.GLFW_KEY_DOWN -> "Down";
            case GLFW.GLFW_KEY_LEFT -> "Left";
            case GLFW.GLFW_KEY_RIGHT -> "Right";
            case GLFW.GLFW_KEY_INSERT -> "Insert";
            case GLFW.GLFW_KEY_DELETE -> "Delete";
            case GLFW.GLFW_KEY_HOME -> "Home";
            case GLFW.GLFW_KEY_END -> "End";
            case GLFW.GLFW_KEY_PAGE_UP -> "Page Up";
            case GLFW.GLFW_KEY_PAGE_DOWN -> "Page Down";
            default -> null;
        };
        if (special != null) return special;
        if (code >= GLFW.GLFW_KEY_F1 && code <= GLFW.GLFW_KEY_F25) return "F" + (code - GLFW.GLFW_KEY_F1 + 1);
        if (code >= GLFW.GLFW_KEY_KP_0 && code <= GLFW.GLFW_KEY_KP_9) return "Num " + (code - GLFW.GLFW_KEY_KP_0);
        String printable = GLFW.glfwGetKeyName(code, 0);
        if (printable != null && !printable.isEmpty()) return printable.toUpperCase();
        return "Key " + code;
    }

    // ---------------------------------------------------------------- arrival sound

    /** Plays the dragon growl. Skipped if sound is off or it just played. */
    static void playArrivalSound() {
        if (!config.soundEnabled) return;
        long now = System.currentTimeMillis();
        if (now - lastSoundMs < 2000) return;
        lastSoundMs = now;
        MinecraftClient client = MinecraftClient.getInstance();
        if (client.player != null) {
            client.player.playSound(DRAGON_SOUND, 1.0f, 0.6f);
        }
    }

    /** For "/tpahere Name" style macros, the player name is the last word. */
    private static String targetOf(TpMacro m) {
        String c = m.command == null ? "" : m.command.trim();
        if (!c.toLowerCase().startsWith("/tp")) return null;
        String[] parts = c.split("\\s+");
        return parts.length >= 2 ? parts[parts.length - 1] : null;
    }

    private static void trackMotion(MinecraftClient client) {
        if (lastWorld != client.world) {
            lastWorld = client.world;
            hasPrev = false;
            nearby.clear();
        }
        boolean fresh = !hasPrev;
        double x = client.player.getX();
        double y = client.player.getY();
        double z = client.player.getZ();
        if (hasPrev) {
            double dx = x - prevX;
            double dy = y - prevY;
            double dz = z - prevZ;
            if (dx * dx + dy * dy + dz * dz > 64.0) {
                playArrivalSound(); // you were teleported
            }
        }
        prevX = x;
        prevY = y;
        prevZ = z;
        hasPrev = true;

        Set<String> targets = new HashSet<>();
        for (TpMacro m : config.macros) {
            String t = targetOf(m);
            if (t != null) targets.add(t.toLowerCase());
        }
        Set<String> present = new HashSet<>();
        if (!targets.isEmpty()) {
            for (PlayerEntity p : client.world.getPlayers()) {
                if (p == client.player) continue;
                if (p.squaredDistanceTo(client.player) > 400.0) continue;
                String key = p.getName().getString().toLowerCase();
                if (targets.contains(key)) {
                    present.add(key);
                    if (!fresh && !nearby.contains(key)) {
                        playArrivalSound(); // a name from one of your macros arrived
                    }
                }
            }
        }
        nearby.clear();
        nearby.addAll(present);
    }

    // ---------------------------------------------------------------- misc + config

    static void say(MinecraftClient client, String msg) {
        if (client != null && client.player != null) {
            client.player.sendMessage(Text.literal("[TP Macro] " + msg), true);
        }
    }

    private static void load() {
        if (!Files.exists(FILE)) return;
        try (Reader r = Files.newBufferedReader(FILE)) {
            Config loaded = GSON.fromJson(r, Config.class);
            if (loaded != null) {
                if (loaded.macros == null) loaded.macros = new ArrayList<>();
                for (TpMacro m : loaded.macros) {
                    if (m.name == null) m.name = "Macro";
                    if (m.command == null) m.command = "";
                    m.seconds = Math.max(MIN_SECONDS, Math.min(MAX_SECONDS, m.seconds));
                }
                config = loaded;
            }
        } catch (IOException | RuntimeException e) {
            e.printStackTrace();
        }
    }

    static void save() {
        try (Writer w = Files.newBufferedWriter(FILE)) {
            GSON.toJson(config, w);
        } catch (IOException e) {
            e.printStackTrace();
        }
    }
}
