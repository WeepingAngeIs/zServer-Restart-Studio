package dev.anya.restartstudio.bare;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.NarratorStatus;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.common.NeoForge;

/**
 * Isolated hosted-only client driver. This source set has no production Studio classes,
 * resources, network handlers or optional emoji mod. It is excluded from the user JAR.
 */
@Mod("restartstudio_bare")
public final class BareClientSmoke {
    private static final String GUIDANCE = "Install Server Restart Studio on your client to open the Studio. Chat announcements still work without it.";
    private static final String MANUAL = "[Studio check] Stopping in 5m 0s. Quiet test announcement.";
    private final Map<String, Object> report = new LinkedHashMap<>();
    private final List<Map<String, Object>> checks = new ArrayList<>();
    private final List<Map<String, Object>> screenshots = new ArrayList<>();
    private long startedAt;
    private long phaseAt;
    private long frames;
    private long captureAfter;
    private String captureName;
    private String captureScope;
    private String observedScheduled;
    private boolean initialized;
    private boolean finished;
    private boolean inTick;
    private int phase;
    private int age;
    private Field messagesField;

    public BareClientSmoke() {
        NeoForge.EVENT_BUS.addListener(this::tick);
        NeoForge.EVENT_BUS.addListener(this::frame);
    }

    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }

    private void tick(ClientTickEvent.Post event) {
        if (finished || inTick) return;
        inTick = true;
        try {
            if (!initialized) initialize();
            age++;
            long now = System.nanoTime();
            if (now - startedAt > 180_000_000_000L || now - phaseAt > 90_000_000_000L) {
                throw new IllegalStateException("Bare-client verification timed out in phase " + phase + "; screen=" + mc().screen);
            }
            if (mc().screen instanceof DisconnectedScreen && phase < 7) {
                throw new IllegalStateException("Unexpected mixed-client disconnect in phase " + phase + ": " + mc().screen);
            }
            switch (phase) {
                case 0 -> {
                    if (!(mc().screen instanceof TitleScreen) || mc().getOverlay() != null) return;
                    require(mc().getUser().getName().equals("StudioOperator"), "Hosted bare client must use dev username StudioOperator");
                    mc().options.guiScale().set(2);
                    mc().options.narrator().set(NarratorStatus.OFF);
                    mc().resizeDisplay();
                    ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                            new ServerData("Disposable mixed-client verification", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
                    next();
                }
                case 1 -> {
                    if (mc().player == null || mc().getConnection() == null || age < 20) return;
                    check("mixed-client-connection", "A real NeoForge client with neither Studio nor Emojiful joined the Studio-enabled dedicated server.");
                    command("restartstudio");
                    next();
                }
                case 2 -> {
                    if (age < 5 || !chatLines().contains(GUIDANCE)) return;
                    report.put("observedCompanionGuidance", GUIDANCE);
                    check("companion-required-for-studio", "The actual /restartstudio response explains the missing client companion; no Studio screen is available in this client.");
                    mc().setScreen(new ChatScreen(""));
                    capture("01-no-companion-guidance.png", "Actual Minecraft chat showing companion-install guidance on a client without Studio.");
                    next();
                }
                case 3 -> {
                    if (captureName != null || age < 5) return;
                    command("srssmoke announce");
                    next();
                }
                case 4 -> {
                    if (age < 5 || !chatLines().contains(MANUAL)) return;
                    require(chatLines().stream().noneMatch(text -> text.contains(":srs_test_fire:")), "Unsupported emoji syntax leaked into fallback chat");
                    report.put("observedManualFallback", MANUAL);
                    check("manual-plain-fallback", "Production server announcement reached ordinary system chat as the expected readable fallback, without an emoji token.");
                    capture("02-no-companion-announcement.png", "Actual plain fallback chat after the production broadcast path; no client companion or emoji renderer.");
                    next();
                }
                case 5 -> {
                    if (captureName != null || age < 5) return;
                    command("srssmoke finish");
                    write("WAITING_FOR_SCHEDULED_SHUTDOWN", null);
                    next();
                }
                case 6 -> {
                    observedScheduled = chatLines().stream()
                            .filter(text -> text.startsWith("[Server] Stopping in ") && text.endsWith("Hosted verification."))
                            .findFirst().orElse(null);
                    if (observedScheduled == null || age < 5) return;
                    require(!observedScheduled.contains(":srs_test_fire:") && !observedScheduled.contains("\u00a7"), "Scheduled fallback contains unresolved rendering syntax");
                    report.put("observedScheduledFallback", observedScheduled);
                    check("scheduled-plain-fallback", "The real scheduler delivered a countdown through vanilla system chat before its scheduled save and stop.");
                    capture("03-no-companion-scheduled-countdown.png", "Actual scheduled countdown seen by the mixed client, before the disposable server's normal stop.");
                    next();
                }
                case 7 -> {
                    if (captureName != null || mc().player != null || age < 10) return;
                    check("scheduled-disconnect-observed", "The connected bare client observed the disposable server disconnect after the scheduler countdown. Separate headless-server evidence verifies the world save and clean process exit.");
                    report.put("chatTranscript", chatLines());
                    write("PASS", null);
                    finished = true;
                    mc().stop();
                }
                default -> throw new IllegalStateException("Unknown bare-client phase " + phase);
            }
        } catch (Throwable failure) {
            fail(failure);
        } finally {
            inTick = false;
        }
    }

    private void initialize() throws Exception {
        initialized = true;
        startedAt = phaseAt = System.nanoTime();
        require(!ModList.get().isLoaded("serverrestartstudio"), "Bare-client run accidentally loaded the production companion");
        require(!ModList.get().isLoaded("emojiful"), "Bare-client run accidentally loaded Emojiful");
        require(!ModList.get().isLoaded("emojicraft"), "Bare-client run accidentally loaded an EmojiCraft mod");
        messagesField = ChatComponent.class.getDeclaredField("allMessages");
        messagesField.setAccessible(true);
        report.put("scenario", "real-client-without-studio-companion-or-emoji");
        report.put("startedUtc", Instant.now().toString());
        report.put("execution", "Real Minecraft 1.21.1 / NeoForge 21.1.249 client under Xvfb/Mesa on a standard disposable GitHub-hosted runner, connected to an actual dedicated server.");
        report.put("clientContainsStudio", false);
        report.put("clientContainsEmojiIntegration", false);
        report.put("captureMethod", "Screenshot.takeScreenshot of the actual Minecraft framebuffer after rendered frames. These are not mockups, HTML previews or composited images.");
        report.put("serverEvidence", "Server-side permission, persistence, save and clean-exit checks are headless and have no screenshots; consult the separate server evidence for those assertions.");
        report.put("limitations", List.of("This verifies the tested NeoForge mixed-client combination, not every loader, third-party font or full Unyielding pack.",
                "The Studio editor requires the client companion; this client receives chat guidance and plain announcements only.",
                "No PufferPanel configuration, live world, TEST instance or host relaunch supervision was used."));
        report.put("checks", checks);
        report.put("screenshots", screenshots);
        check("isolated-client-classpath", "Runtime ModList confirms production Studio, Emojiful and EmojiCraft are all absent.");
        write("RUNNING", null);
    }

    private void frame(RenderFrameEvent.Post event) {
        if (!initialized || finished) return;
        frames++;
        if (captureName == null || frames < captureAfter) return;
        try {
            String name = captureName;
            String scope = captureScope;
            captureName = null;
            Files.createDirectories(output());
            Path path = output().resolve(name);
            try (NativeImage pixels = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                pixels.writeToFile(path);
            }
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("file", name);
            record.put("scope", scope);
            record.put("capturedUtc", Instant.now().toString());
            record.put("screenClass", mc().screen == null ? "in-game HUD" : mc().screen.getClass().getName());
            record.put("frame", frames);
            record.put("framebufferWidth", mc().getWindow().getWidth());
            record.put("framebufferHeight", mc().getWindow().getHeight());
            record.put("guiScale", mc().getWindow().getGuiScale());
            record.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
            screenshots.add(record);
            write("RUNNING", null);
        } catch (Throwable failure) {
            fail(failure);
        }
    }

    private List<String> chatLines() throws IllegalAccessException {
        Object entries = messagesField.get(mc().gui.getChat());
        if (!(entries instanceof List<?> list)) throw new IllegalStateException("Minecraft chat history is unavailable");
        List<String> lines = new ArrayList<>();
        for (Object entry : list) {
            if (!(entry instanceof GuiMessage message)) throw new IllegalStateException("Unexpected Minecraft chat entry type");
            lines.add(message.content().getString());
        }
        return lines;
    }

    private void capture(String name, String scope) {
        require(captureName == null, "A framebuffer capture is already pending");
        captureName = name;
        captureScope = scope;
        captureAfter = frames + 3;
    }

    private void next() {
        System.out.println("RESTART_STUDIO_BARE_PHASE " + phase + " complete");
        phase++;
        age = 0;
        phaseAt = System.nanoTime();
    }

    private static void command(String value) {
        if (mc().getConnection() == null) throw new IllegalStateException("Client disconnected before command");
        mc().getConnection().sendCommand(value);
    }

    private void check(String name, String detail) { checks.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void require(boolean condition, String message) { if (!condition) throw new IllegalStateException(message); }

    private void write(String status, String failure) throws java.io.IOException {
        Files.createDirectories(output());
        report.put("status", status);
        report.put("phase", phase);
        report.put("updatedUtc", Instant.now().toString());
        if (failure != null) report.put("failure", failure);
        Files.writeString(output().resolve("result.json"), new GsonBuilder().setPrettyPrinting().create().toJson(report), StandardCharsets.UTF_8);
    }

    private void fail(Throwable failure) {
        if (finished) return;
        finished = true;
        failure.printStackTrace();
        try {
            StringWriter stack = new StringWriter();
            failure.printStackTrace(new PrintWriter(stack));
            write("FAIL", stack.toString());
        } catch (Exception reportFailure) { reportFailure.printStackTrace(); }
        mc().stop();
    }
}
