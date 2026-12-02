package dev.anya.restartstudio.ui;

import dev.anya.restartstudio.core.FileStateStore;
import dev.anya.restartstudio.server.StudioService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Read-only state/lifecycle observer; every mutation comes from the real operator UI. */
@Mod("restartstudio_ui")
public final class UiObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> COMMANDS = new ArrayList<>();
    private static MinecraftServer server;
    private static Path state;
    private static boolean initialized, failed, window, verified, stopReceived, stopping;
    private static String baselineHash, baselineConfig;
    public UiObserver() {
        UiSupport.require(Boolean.getBoolean("restartstudio.ui") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Disposable hosted UI driver only.");
        NeoForge.EVENT_BUS.addListener(UiObserver::tick);
        NeoForge.EVENT_BUS.addListener(UiObserver::command);
        NeoForge.EVENT_BUS.addListener(UiObserver::stopping);
        NeoForge.EVENT_BUS.addListener(UiObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping) return;
        try {
            if (!initialized) {
                server = event.getServer();
                state = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
                REPORT.put("loadedArtifact", UiSupport.artifact());
                REPORT.put("pid", ProcessHandle.current().pid());
                REPORT.put("screenshots", List.of());
                REPORT.put("scope", "Headless read-only observer; no screenshots. No host or supervisor interaction.");
                REPORT.put("nativeCommands", COMMANDS);
                UiSupport.require(server.isDedicatedServer() && !StudioService.get(server).engine().config().enabled, "Fixture must start inactive on a dedicated server.");
                initialized = true;
                write("RUNNING", "Fresh inactive fixture ready.");
                UiSupport.write(UiSupport.exchange().resolve("server-ready.json"), Map.of("ready", true));
            }
            if (!window && !verified && Files.exists(UiSupport.exchange().resolve("preview-begin.json"))) {
                var config = StudioService.get(server).engine().config();
                UiSupport.require(!config.enabled && config.revision == 1 && config.schedules.size() == 2, "Preview baseline must be the natively approved inactive pair.");
                UiSupport.require(StudioService.get(server).engine().status().occurrences().isEmpty(), "Inactive fixture has pending work.");
                baselineHash = UiSupport.hash(state);
                baselineConfig = UiSupport.JSON.toJson(config);
                window = true;
                REPORT.put("previewBaseline", config);
                UiSupport.write(UiSupport.exchange().resolve("preview-server-ready.json"), Map.of("stateSha256", baselineHash));
            }
            if (window) {
                UiSupport.require(baselineHash.equals(UiSupport.hash(state)), "Preview changed persisted scheduler state.");
                UiSupport.require(baselineConfig.equals(UiSupport.JSON.toJson(StudioService.get(server).engine().config())), "Preview changed approved in-memory configuration.");
                UiSupport.require(StudioService.get(server).engine().status().occurrences().isEmpty() && server.isRunning() && !stopReceived, "Preview scheduled work or stopped the server.");
                if (Files.exists(UiSupport.exchange().resolve("preview-end.json"))) {
                    window = false; verified = true;
                    Map<String, Object> proof = Map.of("status", "PASS", "stateSha256Before", baselineHash,
                            "stateSha256After", UiSupport.hash(state), "serverAlive", server.isRunning(), "pendingOccurrences", 0,
                            "approvedRevision", 1, "verifiedUtc", Instant.now().toString());
                    REPORT.put("previewIsolation", proof);
                    UiSupport.write(UiSupport.exchange().resolve("preview-server-pass.json"), proof);
                    write("RUNNING", "Preview preserved full persisted bytes and approved state.");
                }
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            var source = event.getParseResults().getContext().getSource();
            if (!(source.getEntity() instanceof ServerPlayer player)) return;
            String command = event.getParseResults().getReader().getString();
            COMMANDS.add(Map.of("actor", player.getGameProfile().getName(), "command", command, "utc", Instant.now().toString(), "scope", "Received before command execution"));
            UiSupport.require(!window, "A preview template caused a command during the isolated interval.");
            if (command.equals("stop") || command.equals("/stop")) stopReceived = true;
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            UiSupport.require(verified && stopReceived && !window, "Normal stop occurred before the preview proof.");
            var config = StudioService.get(server).engine().config();
            UiSupport.require(!config.enabled && config.revision == 3 && config.schedules.size() == 2, "Final approved state must retain both schedules and be inactive at revision three.");
            UiSupport.require(config.warningMessage.equals(new dev.anya.restartstudio.core.StudioConfig().warningMessage), "Private draft template was accidentally persisted.");
            REPORT.put("finalApproved", config);
            REPORT.put("normalStopObserved", true);
            stopping = true;
            write("RUNNING", "Native /stop entered the normal save/shutdown lifecycle.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            UiSupport.require(stopping, "Missing normal stopping lifecycle.");
            var saved = new FileStateStore(state).load();
            UiSupport.require(!saved.config.enabled && saved.config.revision == 3 && saved.pending.size() == 2
                    && saved.pending.stream().allMatch(p -> p.warnedSeconds.isEmpty() && p.dueMillis > System.currentTimeMillis())
                    && saved.shutdownGuard.isEmpty(), "Final durable readback differs.");
            REPORT.put("retainedInactiveOccurrences", saved.pending.size());
            REPORT.put("diskReadbackVerified", true);
            write("PASS", "Native UI changes, preview isolation and normal stop completed.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        UiSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception ignored) { ignored.printStackTrace(); }
    }
}
