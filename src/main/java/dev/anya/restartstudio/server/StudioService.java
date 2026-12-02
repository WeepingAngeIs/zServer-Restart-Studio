package dev.anya.restartstudio.server;

import dev.anya.restartstudio.RestartStudio;
import dev.anya.restartstudio.core.*;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import dev.anya.restartstudio.text.MessageStyler;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

import java.io.IOException;
import java.time.*;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

public final class StudioService {
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(remaining|seconds|time|reason|schedule)\\}");
    private static StudioService active;
    private final MinecraftServer server;
    private SchedulerEngine engine;
    private String fault;
    private long lastTick;
    private boolean runtimePaused;
    private StudioService(MinecraftServer server) { this.server = server; }

    public static void started(ServerStartedEvent event) {
        active = new StudioService(event.getServer());
        try { active.initialize(); }
        catch (Exception failure) { active.fault = "Settings could not load; scheduling is inactive. " + safe(failure); RestartStudio.LOG.error(active.fault, failure); }
    }
    private void initialize() throws IOException {
        engine = new SchedulerEngine(new FileStateStore(server.getWorldPath(LevelResource.ROOT)
                .resolve("serverrestartstudio/state.json")), Clock.systemUTC(), new SchedulerEngine.Sink() {
            @Override public void warning(SchedulerEngine.Announcement message) { broadcast(message, false); }
            @Override public boolean shutdown(SchedulerEngine.Announcement message) {
                try {
                    // The engine has already durably consumed this occurrence before any effect.
                    if (!SaveGuard.flush(server)) {
                        RestartStudio.LOG.error("Scheduled stop refused: world/player save reported an error. Server remains running.");
                        return false;
                    }
                    broadcast(message, true);
                    RestartStudio.LOG.info("Clean scheduled STOP requested for {}. Host supervision controls any relaunch.", message.occurrenceId());
                    server.halt(false);
                    return true;
                } catch (Exception failure) {
                    RestartStudio.LOG.error("Scheduled stop refused because saving failed. No forced exit.", failure);
                    return false;
                }
            }
        });
        RestartStudio.LOG.info("Studio loaded: {}. Zone: {}. No automatic import from ServerStopper.",
                engine.config().enabled ? "configured" : "inactive", engine.config().zoneId);
    }
    public static StudioService get(MinecraftServer server) {
        if (active == null || active.server != server) throw new IllegalStateException("Studio is not ready.");
        return active;
    }
    public SchedulerEngine engine() {
        if (engine == null) throw new IllegalStateException(fault == null ? "Studio is not ready." : fault);
        return engine;
    }
    public static boolean authorized(ServerPlayer player) { return player.createCommandSourceStack().hasPermission(2); }
    public static void stopped(ServerStoppedEvent event) { active = null; StudioNetwork.clear(); }
    public static void tick(ServerTickEvent.Post event) {
        if (active == null || active.server != event.getServer() || active.engine == null || active.runtimePaused) return;
        if (ModList.get().isLoaded("serverstopper")) return;
        long now = System.nanoTime();
        if (now - active.lastTick < 1_000_000_000L) return;
        active.lastTick = now;
        try { active.engine.tick(); }
        catch (Exception failure) {
            active.runtimePaused = true;
            active.fault = "Scheduling paused after an error. Review logs, then reload in Studio. " + safe(failure);
            RestartStudio.LOG.error(active.fault, failure);
        }
    }
    public static void commands(RegisterCommandsEvent event) {
        event.getDispatcher().register(Commands.literal("restartstudio").requires(s -> s.hasPermission(2))
                .executes(c -> {
                    ServerPlayer player = c.getSource().getPlayerOrException();
                    feedback(player, "Edit a draft, preview privately, then Save to approve settings.", false); return 1;
                })
                .then(Commands.literal("status").executes(c -> {
                    var value = get(c.getSource().getServer()).snapshot("", false);
                    c.getSource().sendSuccess(() -> Component.literal(value.status()), false); return 1;
                }))
                .then(Commands.literal("reload").executes(c -> {
                    var service = get(c.getSource().getServer());
                    try { service.reload(); c.getSource().sendSuccess(() -> Component.literal("Studio reloaded; expired occurrences will not run."), false); return 1; }
                    catch (Exception e) { c.getSource().sendFailure(Component.literal(safe(e))); return 0; }
                })));
    }
    private void reload() throws IOException {
        if (engine == null) initialize(); else engine.reload();
        fault = null; runtimePaused = false;
    }
    public static void deny(ServerPlayer player) {
        StudioNetwork.snapshot(player, new StudioSnapshot(null, "Permission denied", "Server operator level 2 is required.",
                true, true, System.currentTimeMillis(), List.of()));
        if (!StudioNetwork.companion(player) && player.connection != null)
            player.sendSystemMessage(Component.literal("Server Restart Studio requires operator level 2."));
    }
    public static void feedback(ServerPlayer player, String message, boolean error) {
        if (!authorized(player)) { deny(player); return; }
        if (!StudioNetwork.companion(player)) {
            player.sendSystemMessage(Component.literal("Install Server Restart Studio on your client to open the Studio. Chat announcements still work without it."));
            return;
        }
        try { StudioNetwork.snapshot(player, get(player.server).snapshot(message, error)); }
        catch (Exception failure) {
            StudioNetwork.snapshot(player, new StudioSnapshot(null, "Inactive", safe(failure), true, false, System.currentTimeMillis(), List.of()));
        }
    }
    public StudioSnapshot snapshot(String message, boolean error) {
        SchedulerEngine.Snapshot snapshot = engine().status();
        Instant now = Instant.now();
        String status = ModList.get().isLoaded("serverstopper")
                ? "Blocked: ServerStopper is installed. Complete a one-scheduler cutover first."
                : fault != null ? fault : snapshot.health();
        return new StudioSnapshot(snapshot.config(), status, message, error, false, now.toEpochMilli(),
                snapshot.occurrences().stream().map(o -> new StudioSnapshot.Occurrence(o.occurrenceId(), o.scheduleId(),
                        o.scheduleName(), o.reason(), o.originalDue().toString(), o.due().toString(),
                        Math.max(0, Duration.between(now, o.due()).getSeconds()), o.deferrals(), o.deferredMinutes())).toList());
    }
    public static void request(ServerPlayer player, StudioNetwork.RequestPayload request) {
        if (!authorized(player)) { deny(player); return; }
        try {
            StudioService service = get(player.server);
            StudioNetwork.validateJson(request.json());
            switch (request.action()) {
                case "open" -> feedback(player, "Loaded server settings. Unsaved edits are drafts.", false);
                case "save" -> {
                    StudioConfig draft = decode(request.json());
                    if (draft.enabled && ModList.get().isLoaded("serverstopper"))
                        throw new IllegalArgumentException("ServerStopper is installed. Remove the old scheduler during an approved cutover before enabling Studio.");
                    service.engine().update(draft, request.revision());
                    service.runtimePaused = false; service.fault = null;
                    RestartStudio.LOG.info("Settings revision {} approved by {}.", service.engine().config().revision, player.getGameProfile().getName());
                    feedback(player, service.engine().config().enabled
                            ? "Saved. Scheduler is enabled."
                            : "Saved. Scheduler is inactive.", false);
                }
                case "preview" -> {
                    if (!StudioNetwork.companion(player)) throw new IllegalArgumentException("The Studio client companion is required for a private preview.");
                    StudioConfig draft = decode(request.json());
                    int seconds = request.number();
                    if (seconds < 0 || seconds > 86400) throw new IllegalArgumentException("Preview countdown must be 0–86400 seconds.");
                    ScheduleSpec schedule = draft.schedules.stream().filter(s -> s.id.equals(request.key())).findFirst().orElse(null);
                    var announcement = new SchedulerEngine.Announcement("preview", schedule == null ? "preview" : schedule.id,
                            schedule == null ? "Example schedule" : schedule.name,
                            schedule == null ? "Scheduled maintenance" : schedule.reason, Instant.now().plusSeconds(seconds), seconds, draft);
                    // Private reply only; no engine call, disk write, broadcast, sound, or stop path.
                    StudioNetwork.announcement(player, payload(announcement, seconds == 0, true));
                    RestartStudio.LOG.info("Private Studio preview for {} ({} seconds); settings unchanged.", player.getGameProfile().getName(), seconds);
                }
                case "defer", "cancel" -> {
                    if (request.revision() != service.engine().config().revision)
                        throw new IllegalArgumentException("Settings changed since this screen opened. Reload before controlling an occurrence.");
                    if (request.action().equals("defer")) service.engine().defer(request.key(), request.number());
                    else service.engine().cancel(request.key());
                    RestartStudio.LOG.info("Occurrence {} {} by {}.", request.key(), request.action(), player.getGameProfile().getName());
                    feedback(player, request.action().equals("defer") ? "Occurrence deferred within its limits." : "This occurrence was explicitly cancelled.", false);
                }
                case "reload" -> { service.reload(); feedback(player, "Reloaded. Expired occurrences will not run.", false); }
                default -> throw new IllegalArgumentException("Unknown Studio action.");
            }
        } catch (Exception failure) { feedback(player, safe(failure), true); }
    }
    private static StudioConfig decode(String json) {
        StudioConfig value = StudioNetwork.GSON.fromJson(json, StudioConfig.class);
        if (value == null) throw new IllegalArgumentException("The settings draft is empty.");
        value.validate();
        return value;
    }
    public void broadcast(SchedulerEngine.Announcement message, boolean last) {
        var payload = payload(message, last, false);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (StudioNetwork.companion(player)) StudioNetwork.announcement(player, payload);
            else player.sendSystemMessage(Component.literal(MessageStyler.plain(payload.fallback())));
        }
        RestartStudio.LOG.info("Announcement: {}", MessageStyler.plain(payload.fallback()));
    }
    public static StudioNetwork.AnnouncementPayload payload(SchedulerEngine.Announcement value, boolean last, boolean preview) {
        StudioConfig c = value.config();
        String text = expand(last ? c.finalMessage : c.warningMessage, value);
        String fallback = MessageStyler.plain(expand(last ? c.finalFallback : c.warningFallback, value));
        if (text.length() > 4096 || fallback.length() > 4096) throw new IllegalArgumentException("Expanded announcement is too long.");
        return new StudioNetwork.AnnouncementPayload(text, fallback, preview);
    }
    public static String expand(String template, SchedulerEngine.Announcement value) {
        // One pass: substituted reason/name text is never parsed as another placeholder or a command.
        Matcher matcher = PLACEHOLDER.matcher(template); StringBuilder result = new StringBuilder();
        while (matcher.find()) {
            String replacement = switch (matcher.group(1)) {
                case "remaining" -> remaining(value.secondsRemaining());
                case "seconds" -> Long.toString(value.secondsRemaining());
                case "time" -> DateTimeFormatter.ofPattern("uuuu-MM-dd HH:mm z").withZone(ZoneId.of(value.config().zoneId)).format(value.due());
                case "schedule" -> value.scheduleName();
                default -> value.reason();
            };
            matcher.appendReplacement(result, Matcher.quoteReplacement(replacement));
        }
        matcher.appendTail(result); return result.toString();
    }
    private static String remaining(long seconds) {
        if (seconds >= 3600) return seconds / 3600 + "h " + (seconds % 3600) / 60 + "m";
        if (seconds >= 60) return seconds / 60 + "m " + seconds % 60 + "s";
        return seconds + "s";
    }
    private static String safe(Exception failure) {
        String text = failure.getMessage();
        if (text == null || text.isBlank()) text = "Studio could not complete the action. Check the server log.";
        return text.substring(0, Math.min(400, text.length()));
    }
}
