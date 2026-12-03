package dev.anya.restartstudio.access;

import com.google.gson.JsonObject;
import dev.anya.restartstudio.core.PersistentState;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import dev.anya.restartstudio.server.StudioService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Read-only authoritative observation. No dispatch, fake packets, clock changes or scheduler writes. */
@Mod("restartstudio_access")
public final class AccessObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> COMMANDS = new ArrayList<>();
    private static final String BOOT = UUID.randomUUID().toString();
    private static final long PID = ProcessHandle.current().pid();
    private static MinecraftServer server;
    private static Path statePath;
    private static boolean initialized, failed, stopping, nativeStop, verified, denied, operatorOpened;
    private static long started, baselineTick, baselineMillis, operatorProofMillis;
    private static String baselineHash;
    private static AccessSupport.Plan plan;
    private static PersistentState baseline;
    public AccessObserver() {
        require(Boolean.getBoolean("restartstudio.access") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only.");
        NeoForge.EVENT_BUS.addListener(AccessObserver::tick);
        NeoForge.EVENT_BUS.addListener(AccessObserver::command);
        NeoForge.EVENT_BUS.addListener(AccessObserver::stopping);
        NeoForge.EVENT_BUS.addListener(AccessObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping || nativeStop) return;
        try {
            if (!initialized) initialize(event.getServer());
            long now = System.currentTimeMillis();
            require(now - started < 480_000, "Observer timeout.");
            PersistentState value = disk(); sameMemory(value);
            if (baseline == null && exists("01-baseline-result.json")) {
                plan = AccessSupport.read("plan.json", AccessSupport.Plan.class);
                var c = value.config;
                require(c.enabled && c.revision == 1 && c.zoneId.equals("UTC") && c.schedules.size() == 1
                        && c.warningSeconds.equals(List.of(600, 300, 60, 10)), "Wrong future baseline or changed default warning thresholds.");
                var schedule = c.schedules.getFirst();
                require(schedule.enabled && schedule.kind == ScheduleSpec.Kind.ONCE && schedule.name.equals(AccessSupport.NAME)
                        && schedule.reason.equals(AccessSupport.REASON) && schedule.date.equals(plan.date()) && schedule.time.equals(plan.time()), "Wrong baseline entry.");
                require(value.pending.size() == 1 && value.history.isEmpty() && value.consumedThrough.isEmpty()
                        && value.shutdownGuard.isEmpty() && value.pausedReason.isEmpty(), "One clean pending occurrence required.");
                var pending = value.pending.getFirst();
                require(pending.originalDueMillis == plan.dueMillis() && pending.dueMillis == plan.dueMillis()
                        && pending.deferrals == 0 && pending.deferredMinutes == 0 && pending.warnedSeconds.isEmpty()
                        && plan.dueMillis() - now > 82_000_000, "Baseline is not safely distant and untouched.");
                assertReply(AccessSupport.read("01-baseline-result.json", StudioSnapshot.class), value);
                baseline = value.copy(); baselineHash = AccessSupport.hash(statePath);
                baselineTick = server.overworld().getGameTime(); baselineMillis = now;
                var proof = proof(value, "Native operator setup establishes the nonempty approved baseline. Headless disk/live evidence; no screenshot.");
                proof.put("plan", plan); proof.put("players", players());
                signal("01-baseline-proof.json", proof); REPORT.put("baseline", proof);
                write("RUNNING", "Approved future entry captured; observing only the ordinary access boundary.");
            }
            if (baseline == null) return;
            unchanged(value); players();
            if (!denied && exists("witness-denial-captured.json")) {
                var receipt = AccessSupport.read("witness-denial-captured.json", JsonObject.class);
                assertDenial(receipt);
                require(receipt.get("attemptMillis").getAsLong() >= baselineMillis, "Denial predates approved baseline.");
                var proof = proof(value, "Regular player's native /restartstudio failed with vanilla command feedback; no Studio/snapshot, no state change. Headless authoritative proof; no screenshot.");
                proof.put("nativeClientDenial", receipt); proof.put("players", players());
                signal("02-denied-proof.json", proof); REPORT.put("regularDenial", proof); denied = true;
                write("RUNNING", "Ordinary non-operator entry denied without changing the approved schedule or pending occurrence.");
            }
            if (denied && !operatorOpened && exists("03-operator-result.json")) {
                var reply = AccessSupport.read("03-operator-result.json", StudioSnapshot.class); assertReply(reply, value);
                require(AccessSupport.snapshotState(reply).equals(AccessSupport.snapshotState(AccessSupport.read("01-baseline-result.json", StudioSnapshot.class))), "Operator reopened a different snapshot.");
                require(COMMANDS.stream().filter(x -> x.get("role").equals("operator") && x.get("command").equals("restartstudio")).count() == 2,
                        "Expected native baseline opening and native positive-control reopening.");
                var proof = proof(value, "Operator opened the same native entry on the same server after regular denial. Headless snapshot/disk equality; no screenshot.");
                proof.put("snapshot", reply); proof.put("players", players());
                signal("03-operator-proof.json", proof); REPORT.put("operatorAccess", proof);
                operatorOpened = true; operatorProofMillis = now;
            }
            if (operatorOpened && !verified && exists("operator-entry-captured.json") && exists("witness-final.json") && now - operatorProofMillis >= 1_000) {
                assertDenial(AccessSupport.read("witness-final.json", JsonObject.class));
                var proof = proof(value, "Paired native permission check completed on one uninterrupted disposable server. No scheduler/warning/cancel matrix or restart.");
                proof.put("worldTicksSinceBaseline", server.overworld().getGameTime() - baselineTick);
                proof.put("millisecondsSinceBaseline", now - baselineMillis);
                proof.put("registeredCommandGuard", players()); proof.put("serverAlive", server.isRunning());
                signal("04-access-proof.json", proof); REPORT.put("pairedAccess", proof); verified = true;
                signal("server-pass.json", Map.of("status", "PASS", "serverAlive", true, "bootId", BOOT));
                write("RUNNING", "Native regular denial/operator access passed with byte-identical approved state.");
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize(MinecraftServer current) throws Exception {
        server = current; started = System.currentTimeMillis();
        statePath = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
        REPORT.put("pid", PID); REPORT.put("bootId", BOOT); REPORT.put("loadedArtifact", AccessSupport.artifact());
        REPORT.put("nativeCommands", COMMANDS); REPORT.put("screenshots", List.of());
        REPORT.put("scope", "Read-only command permission, approved disk/live state and same-boot lifecycle. Headless logs/results; no screenshot.");
        PersistentState value = disk(); sameMemory(value);
        require(server.isDedicatedServer() && !value.config.enabled && value.config.revision == 0 && value.pending.isEmpty(), "Fresh inactive dedicated fixture required.");
        REPORT.put("freshState", value); initialized = true; write("RUNNING", "Read-only observer ready.");
        signal("server-ready.json", Map.of("ready", true, "pid", PID, "bootId", BOOT));
    }
    private static PersistentState disk() throws Exception {
        PersistentState value = AccessSupport.JSON.fromJson(Files.readString(statePath), PersistentState.class); value.validate(); return value;
    }
    private static void unchanged(PersistentState value) throws Exception {
        require(baselineHash.equals(AccessSupport.hash(statePath))
                && AccessSupport.JSON.toJsonTree(baseline).equals(AccessSupport.JSON.toJsonTree(value))
                && server.isRunning(), "Access attempt changed approved disk state or stopped the server.");
    }
    private static List<Map<String, Object>> players() {
        require(server.getPlayerList().getPlayers().size() == 2, "Exactly two connected synthetic players required.");
        List<Map<String, Object>> result = new ArrayList<>();
        var node = server.getCommands().getDispatcher().getRoot().getChild("restartstudio");
        require(node != null, "Native command root absent.");
        for (var player : server.getPlayerList().getPlayers()) {
            String name = player.getGameProfile().getName();
            require(List.of("StudioOperator", "StudioWitness").contains(name), "Unexpected fixture player.");
            boolean operator = name.equals("StudioOperator");
            boolean guard = node.canUse(player.createCommandSourceStack());
            require(StudioNetwork.companion(player) && StudioService.authorized(player) == operator && guard == operator
                    && (operator ? player.hasPermissions(4) : !player.hasPermissions(1)), "Wrong exact companion, permission or native root guard.");
            result.add(Map.of("role", operator ? "operator" : "witness", "permissionLevel", operator ? 4 : 0,
                    "authorized", StudioService.authorized(player), "registeredCommandCanUse", guard, "exactCompanion", true));
        }
        return result;
    }
    private static void sameMemory(PersistentState value) {
        var live = StudioService.get(server).engine().status();
        require(AccessSupport.JSON.toJsonTree(live.config()).equals(AccessSupport.JSON.toJsonTree(value.config))
                && live.occurrences().size() == value.pending.size() && !live.clockPaused(), "Disk/live config or count differs.");
        if (value.config.enabled) require(live.health().startsWith("Active."), "Scheduler is not active.");
        for (var pending : value.pending) {
            var actual = live.occurrences().stream().filter(x -> x.occurrenceId().equals(pending.occurrenceId)).findFirst().orElseThrow();
            require(actual.due().toEpochMilli() == pending.dueMillis && actual.originalDue().toEpochMilli() == pending.originalDueMillis
                    && actual.warnedSeconds().equals(pending.warnedSeconds) && actual.deferrals() == pending.deferrals
                    && actual.deferredMinutes() == pending.deferredMinutes, "Disk/live occurrence differs.");
        }
    }
    private static void assertReply(StudioSnapshot reply, PersistentState value) {
        require(!reply.error() && !reply.denied() && reply.status().startsWith("Active.")
                && AccessSupport.JSON.toJsonTree(reply.config()).equals(AccessSupport.JSON.toJsonTree(value.config))
                && reply.occurrences().size() == value.pending.size(), "Native operator reply differs from disk.");
    }
    private static void assertDenial(JsonObject value) {
        require(value.get("status").getAsString().equals("PASS") && value.get("snapshots").getAsInt() == 0
                && !value.get("studioEverOpened").getAsBoolean() && value.get("announcements").getAsInt() == 0 && value.get("previews").getAsInt() == 0
                && value.getAsJsonArray("chatErrors").size() == 1 && value.getAsJsonArray("chatErrors").get(0).getAsString().contains("Unknown or incomplete command"), "Missing ordinary native denial.");
    }
    private static Map<String, Object> proof(PersistentState value, String scope) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "PASS"); result.put("scope", scope); result.put("utc", Instant.now().toString());
        result.put("pid", PID); result.put("bootId", BOOT); result.put("baselineSha256", baselineHash);
        result.put("currentSha256", AccessSupport.hash(statePath)); result.put("state", value);
        return result;
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            if (!(event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer player)) return;
            String text = event.getParseResults().getReader().getString(), name = player.getGameProfile().getName();
            require(List.of("StudioOperator", "StudioWitness").contains(name) && List.of("restartstudio", "stop").contains(text), "Unexpected fixture command.");
            boolean operator = name.equals("StudioOperator");
            require(operator || text.equals("restartstudio"), "Regular player attempted something outside the access check.");
            COMMANDS.add(Map.of("command", text, "role", operator ? "operator" : "witness", "utc", Instant.now().toString()));
            if (text.equals("stop")) { require(operator && verified && exists("client-complete.json"), "Fixture cleanup preceded completed access proof."); nativeStop = true; }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            require(nativeStop && verified && baselineHash.equals(AccessSupport.hash(statePath)), "Unexpected scheduled stop or changed state.");
            REPORT.put("finalState", disk()); REPORT.put("normalStopObserved", true); stopping = true;
            write("RUNNING", "Explicit cleanup entered Minecraft's normal save/shutdown path after the access proof.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            require(stopping && baselineHash.equals(AccessSupport.hash(statePath)), "Approved disk state changed during cleanup.");
            REPORT.put("diskReadbackVerified", true); write("PASS", "Exact beta.3: ordinary regular-player entry denied; operator UI opens on the same server; approved schedule bytes unchanged.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static boolean exists(String name) { return Files.exists(AccessSupport.exchange().resolve(name)); }
    private static void signal(String name, Object value) throws Exception { AccessSupport.write(AccessSupport.exchange().resolve(name), value); }
    private static void require(boolean condition, String detail) { AccessSupport.require(condition, detail); }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        AccessSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
    }
}
