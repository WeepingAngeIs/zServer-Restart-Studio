package dev.anya.restartstudio.smoke;

import com.mojang.authlib.GameProfile;
import dev.anya.restartstudio.RestartStudio;
import dev.anya.restartstudio.core.*;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.server.SaveGuard;
import dev.anya.restartstudio.server.StudioService;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.*;

/** Separate test mod/source set. Never packaged into the user JAR. */
@Mod("restartstudio_smoke")
public final class SmokeMod {
    private static final BlockPos SENTINEL = new BlockPos(4, 6, 4);
    private static final List<String> checks = new ArrayList<>();
    private static String inject;
    private static boolean initialized, complete, failed, armed;
    private static long startNanos, restartCheckAt;
    private static String previewBefore;
    private static Path evidence;
    private static Map<String, Object> loadedArtifact = Map.of("verified", false);
    private static final String PHASE = System.getProperty("restartstudio.phase", "initial");

    public SmokeMod() {
        if (!Boolean.getBoolean("restartstudio.smoke")) throw new IllegalStateException("CI-only mod requires its explicit test flag.");
        NeoForge.EVENT_BUS.addListener(SmokeMod::tick);
        NeoForge.EVENT_BUS.addListener(SmokeMod::commands);
        NeoForge.EVENT_BUS.addListener(SmokeMod::saveEvent);
        NeoForge.EVENT_BUS.addListener(SmokeMod::stopped);
    }
    private static void saveEvent(LevelEvent.Save event) {
        if ("WARN".equals(inject)) RestartStudio.LOG.warn("INJECTED_CI_SAVE_WARNING: failed player data save simulation");
        if ("ERROR".equals(inject)) RestartStudio.LOG.error("INJECTED_CI_SAVE_ERROR: swallowed world save error simulation");
    }
    private static void tick(ServerTickEvent.Post event) {
        MinecraftServer server = event.getServer();
        try {
            if (!initialized) {
                initialized = true; startNanos = System.nanoTime();
                evidence = Path.of("evidence"); Files.createDirectories(evidence);
                require(server.isDedicatedServer(), "Actual dedicated server required");
                loadedArtifact = PackagedJarCheck.verify();
                require(Boolean.TRUE.equals(loadedArtifact.get("verified")), "Runtime loader selected the exact packaged production JAR");
                RestartStudio.LOG.info("Hosted runtime verified production JAR {} SHA-256 {}", loadedArtifact.get("loadedPath"), loadedArtifact.get("sha256"));
                var service = StudioService.get(server);
                if (PHASE.equals("restart")) {
                    require(server.overworld().getBlockState(SENTINEL).is(Blocks.GOLD_BLOCK), "Saved sentinel block survived process restart");
                    require(service.engine().config().enabled, "Approved settings survived process restart");
                    require(service.engine().status().occurrences().isEmpty(), "Consumed one-off does not repeat after restart");
                    restartCheckAt = System.nanoTime() + 3_000_000_000L;
                } else {
                    require(!service.engine().config().enabled, "Fresh installation is inactive");
                    require(service.engine().config().schedules.isEmpty(), "No guessed import or implicit schedules");
                    ServerPlayer outsider = new ServerPlayer(server, server.overworld(),
                            new GameProfile(UUID.nameUUIDFromBytes("NoPermission".getBytes(java.nio.charset.StandardCharsets.UTF_8)), "NoPermission"),
                            ClientInformation.createDefault());
                    require(!StudioService.authorized(outsider), "Non-operator fixture has no authority");
                    String before = StudioNetwork.GSON.toJson(service.engine().config());
                    StudioConfig forged = service.engine().config(); forged.enabled = true;
                    for (String action : List.of("open", "save", "preview", "defer", "cancel", "reload"))
                        StudioService.request(outsider, new StudioNetwork.RequestPayload(action,
                                StudioNetwork.GSON.toJson(forged), "forged", 5, forged.revision));
                    require(before.equals(StudioNetwork.GSON.toJson(service.engine().config())), "All non-operator server handlers reject before mutation");
                    inject = "WARN";
                    require(!SaveGuard.flush(server), "Swallowed save WARN vetoes stop");
                    inject = "ERROR";
                    require(!SaveGuard.flush(server), "Swallowed save ERROR vetoes stop");
                    inject = null;
                    require(server.isRunning(), "Server remains running after failed-save vetoes");
                    server.overworld().setBlockAndUpdate(SENTINEL, Blocks.GOLD_BLOCK.defaultBlockState());
                    require(SaveGuard.flush(server), "Normal world/player flush succeeds");
                    Files.writeString(evidence.resolve("ready.txt"), "Dedicated disposable server ready.\n");
                    write("RUNNING", "Waiting for real connected client checks.");
                }
            }
            if (PHASE.equals("restart") && !complete && System.nanoTime() >= restartCheckAt) {
                require(server.isRunning(), "No duplicate stop during resumed ticks");
                complete = true; write("PASS", "Headless restart checks; no screenshot."); server.halt(false);
            }
            if (!complete && System.nanoTime() - startNanos > 600_000_000_000L)
                throw new IllegalStateException("Hosted client did not complete within ten minutes");
        } catch (Throwable failure) { fail(server, failure); }
        finally { inject = null; }
    }
    private static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("srssmoke")
                .requires(source -> source.getTextName().equals("StudioOperator") || source.hasPermission(4))
                .then(Commands.literal("announce").executes(context -> {
                    var server = context.getSource().getServer();
                    var service = StudioService.get(server); var config = service.engine().config();
                    config.warningMessage = ":srs_test_fire: &6[Studio check] &eStopping in {remaining}. &fQuiet test announcement.";
                    config.warningFallback = "[Studio check] Stopping in {remaining}. Quiet test announcement.";
                    service.broadcast(new SchedulerEngine.Announcement("manual-test", "test", "Hosted evidence", "Hosted test",
                            Instant.now().plusSeconds(300), 300, config), false);
                    checks.add("Styled manual announcement used production delivery path"); return 1;
                }))
                .then(Commands.literal("markpreview").executes(context -> {
                    previewBefore = previewState(context.getSource().getServer()); return 1;
                }))
                .then(Commands.literal("assertpreview").executes(context -> {
                    try {
                        require(previewBefore != null && previewBefore.equals(previewState(context.getSource().getServer())),
                                "Private preview leaves approved config and pending occurrences unchanged");
                        write("RUNNING", "Preview isolation checked against real server state."); return 1;
                    } catch (Throwable failure) { fail(context.getSource().getServer(), failure); return 0; }
                }))
                .then(Commands.literal("deop").executes(context -> {
                    var player = context.getSource().getPlayerOrException();
                    context.getSource().getServer().getPlayerList().deop(player.getGameProfile()); return 1;
                }))
                .then(Commands.literal("reop").executes(context -> {
                    var player = context.getSource().getPlayerOrException();
                    context.getSource().getServer().getPlayerList().op(player.getGameProfile()); return 1;
                }))
                .then(Commands.literal("finish").executes(context -> {
                    try {
                        var server = context.getSource().getServer(); var service = StudioService.get(server);
                        StudioConfig config = service.engine().config();
                        config.enabled = true; config.zoneId = "UTC";
                        config.warningSeconds = new ArrayList<>(List.of(30, 10, 3));
                        config.warningMessage = ":srs_test_fire: &6[Server] &eStopping in {remaining}. &fHosted verification.";
                        config.warningFallback = "[Server] Stopping in {remaining}. Hosted verification.";
                        config.finalMessage = ":srs_test_fire: &6[Server] &eSaved. Stopping now.";
                        config.finalFallback = "[Server] Saved. Stopping now.";
                        ZonedDateTime target = Instant.now().atZone(ZoneOffset.UTC).plusMinutes(1).withSecond(0).withNano(0);
                        if (Duration.between(Instant.now(), target).getSeconds() < 15) target = target.plusMinutes(1);
                        ScheduleSpec schedule = new ScheduleSpec(); schedule.id = "hosted-clean-stop";
                        schedule.name = "Hosted clean stop"; schedule.kind = ScheduleSpec.Kind.ONCE;
                        schedule.date = target.toLocalDate().toString(); schedule.time = target.format(DateTimeFormatter.ofPattern("HH:mm"));
                        config.schedules = new ArrayList<>(List.of(schedule));
                        service.engine().update(config, config.revision);
                        require(!service.engine().status().occurrences().isEmpty(), "One-off real-time shutdown is armed on disposable server");
                        armed = true;
                        context.getSource().sendSuccess(() -> Component.literal("Hosted checks complete; waiting for the scheduled clean stop."), false);
                        write("RUNNING", "Awaiting actual save and clean process exit."); return 1;
                    } catch (Throwable failure) { fail(context.getSource().getServer(), failure); return 0; }
                })));
    }
    private static String previewState(MinecraftServer server) {
        var snapshot = StudioService.get(server).engine().status();
        // Explicit string fields avoid Java module reflection into Instant.
        return StudioNetwork.GSON.toJson(snapshot.config()) + snapshot.occurrences().toString();
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            if (!PHASE.equals("restart")) {
                require(armed, "Process stopped only after the test explicitly armed a schedule");
                Path data = event.getServer().getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
                String state = Files.readString(data);
                require(state.contains("hosted-clean-stop"), "Consumed occurrence is durable on disk");
                require(state.contains("REQUESTED"), "Successful shutdown request was journaled");
                complete = true; write("PASS", "Real dedicated-server save and clean exit; headless server evidence has no screenshot.");
            }
        } catch (Throwable failure) { failed = true; try { write("FAIL", failure.toString()); } catch (Exception ignored) { } }
    }
    private static void require(boolean condition, String check) {
        if (!condition) throw new IllegalStateException(check);
        checks.add(check);
    }
    private static void write(String status, String detail) throws java.io.IOException {
        if (evidence == null) return;
        Files.writeString(evidence.resolve("server-" + PHASE + ".json"), StudioNetwork.GSON.toJson(Map.of(
                "status", status, "phase", PHASE, "scope", "Actual dedicated NeoForge 21.1.249 server on a disposable hosted runner",
                "detail", detail, "checks", checks, "screenshots", List.of(), "loadedArtifact", loadedArtifact)));
    }
    private static void fail(MinecraftServer server, Throwable failure) {
        failed = true; inject = null; RestartStudio.LOG.error("Hosted verification failed", failure);
        try { write("FAIL", failure.toString()); } catch (Exception ignored) { }
        server.halt(false);
    }
}
