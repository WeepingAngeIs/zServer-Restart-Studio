package dev.anya.restartstudio.panel;

import dev.anya.restartstudio.core.FileStateStore;
import dev.anya.restartstudio.server.StudioService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Scheduler observation is read-only. Only the disposable vanilla scene is prepared here. */
@Mod("restartstudio_panel")
public final class PanelObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> COMMANDS = new ArrayList<>();
    private static MinecraftServer server;
    private static Path state;
    private static boolean initialized, failed, watching, verified, nativeStop, stopping;
    private static String baselineHash, baselineConfig;
    private static long baselineTick;
    public PanelObserver() {
        PanelSupport.require(Boolean.getBoolean("restartstudio.panel") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only.");
        NeoForge.EVENT_BUS.addListener(PanelObserver::tick);
        NeoForge.EVENT_BUS.addListener(PanelObserver::command);
        NeoForge.EVENT_BUS.addListener(PanelObserver::stopping);
        NeoForge.EVENT_BUS.addListener(PanelObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping) return;
        try {
            if (!initialized) {
                server = event.getServer(); state = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
                REPORT.put("loadedArtifact", PanelSupport.artifact()); REPORT.put("pid", ProcessHandle.current().pid());
                REPORT.put("screenshots", List.of()); REPORT.put("nativeCommands", COMMANDS);
                REPORT.put("scope", "Headless read-only scheduler/lifecycle proof: no screenshot. Scene uses only vanilla blocks in this disposable world.");
                PanelSupport.require(server.isDedicatedServer() && !StudioService.get(server).engine().config().enabled, "Expected fresh inactive dedicated fixture.");
                scene(); initialized = true; write("RUNNING", "Disposable scene and inactive scheduler ready.");
                PanelSupport.write(PanelSupport.exchange().resolve("server-ready.json"), Map.of("ready", true));
            }
            if (!watching && !verified && Files.exists(PanelSupport.exchange().resolve("visual-begin.json"))) {
                var config = StudioService.get(server).engine().config();
                PanelSupport.require(!config.enabled && config.revision == 1 && config.schedules.size() == 5, "Expected five natively saved inactive schedules.");
                PanelSupport.require(StudioService.get(server).engine().status().occurrences().isEmpty(), "Inactive fixture unexpectedly scheduled work.");
                baselineHash = PanelSupport.hash(state); baselineConfig = PanelSupport.JSON.toJson(config);
                baselineTick = server.overworld().getGameTime(); watching = true;
                REPORT.put("approvedBaseline", config);
                PanelSupport.write(PanelSupport.exchange().resolve("visual-server-ready.json"), Map.of("stateSha256", baselineHash));
            }
            if (watching) {
                PanelSupport.require(baselineHash.equals(PanelSupport.hash(state))
                        && baselineConfig.equals(PanelSupport.JSON.toJson(StudioService.get(server).engine().config())), "Visual navigation/preview changed approved state.");
                PanelSupport.require(server.isRunning() && !nativeStop && StudioService.get(server).engine().status().occurrences().isEmpty(), "Visual interaction caused a stop or pending work.");
                if (Files.exists(PanelSupport.exchange().resolve("visual-end.json"))) {
                    long elapsed = server.overworld().getGameTime() - baselineTick;
                    PanelSupport.require(elapsed >= 100, "Live world did not continue ticking during panel use.");
                    watching = false; verified = true;
                    Map<String, Object> proof = Map.of("status", "PASS", "stateSha256Before", baselineHash,
                            "stateSha256After", PanelSupport.hash(state), "worldTicksDuringMenus", elapsed,
                            "pendingOccurrences", 0, "approvedRevision", 1, "serverAlive", true);
                    REPORT.put("statePreservation", proof); PanelSupport.write(PanelSupport.exchange().resolve("visual-server-pass.json"), proof);
                    write("RUNNING", "Original state bytes retained while the live world continued ticking.");
                }
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void scene() {
        var level = server.overworld();
        for (int x = -14; x <= 14; x++) for (int z = -16; z <= 14; z++) {
            var floor = Math.abs(x) <= 2 ? Blocks.STONE_BRICKS : Blocks.GRASS_BLOCK;
            level.setBlockAndUpdate(new BlockPos(x, -61, z), floor.defaultBlockState());
        }
        for (int x = -11; x <= 11; x++) for (int y = -60; y <= -53; y++) {
            if (Math.abs(x) <= 2 && y < -55) continue;
            var wall = y == -53 || x % 4 == 0 ? Blocks.QUARTZ_BLOCK : (x < 0 ? Blocks.BLUE_CONCRETE : Blocks.RED_CONCRETE);
            level.setBlockAndUpdate(new BlockPos(x, y, 9), wall.defaultBlockState());
        }
        for (int treeX : List.of(-9, 9)) {
            for (int y = -60; y <= -56; y++) level.setBlockAndUpdate(new BlockPos(treeX, y, 0), Blocks.OAK_LOG.defaultBlockState());
            for (int dx = -2; dx <= 2; dx++) for (int dz = -2; dz <= 2; dz++) for (int dy = 0; dy < 3; dy++) {
                if (Math.abs(dx) + Math.abs(dz) + dy > 5) continue;
                level.setBlockAndUpdate(new BlockPos(treeX + dx, -56 + dy, dz), Blocks.OAK_LEAVES.defaultBlockState());
            }
        }
        REPORT.put("scene", "Bounded vanilla stone path, red/blue quartz arch and oak trees. No imported asset or private pack input.");
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            if (!(event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer)) return;
            String text = event.getParseResults().getReader().getString();
            boolean setup = List.of("tp @s 0.5 -60 -12.5 0 -5", "gamerule doDaylightCycle false", "time set noon", "weather clear").contains(text);
            PanelSupport.require(text.equals("restartstudio") || text.equals("stop") || (setup && !watching && !verified), "Unexpected fixture command.");
            COMMANDS.add(Map.of("command", text, "utc", Instant.now().toString()));
            if (text.equals("stop")) {
                PanelSupport.require(verified && Files.exists(PanelSupport.exchange().resolve("client-complete.json")), "Stop before visual verification.");
                nativeStop = true;
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            PanelSupport.require(verified && nativeStop && baselineHash.equals(PanelSupport.hash(state)), "Unexpected stop/state change.");
            stopping = true; REPORT.put("normalStopObserved", true); write("RUNNING", "Native fixture stop entered normal shutdown.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            var saved = new FileStateStore(state).load();
            PanelSupport.require(stopping && baselineHash.equals(PanelSupport.hash(state)) && !saved.config.enabled
                    && saved.config.revision == 1 && saved.config.schedules.size() == 5 && saved.pending.isEmpty()
                    && saved.shutdownGuard.isEmpty(), "Final persisted state differs.");
            REPORT.put("diskReadbackVerified", true); write("PASS", "Native compact/translucent UI verification preserved approved scheduler state.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        PanelSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
    }
}
