package dev.anya.restartstudio.warning;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import dev.anya.restartstudio.net.StudioSnapshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import net.neoforged.fml.ModList;

public final class WarningSupport {
    public static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    public static final String SHA = "70384c25a2baf63583829d32af7077fba825fadd42b54f7d5e66fa2f3cfbf6e6";
    public static final String SOURCE_COMMIT = "7c72c4ad4ed4b8bd55db1a44663f3c8606c230e0";
    public static final long SOURCE_RUN = 46935547556L;
    public static final String NAME = "Beta3 warning run";
    public static final String REASON = "Disposable warning check";
    public static final String SAVED = "Saved. Scheduler is enabled.";
    public static final String CANCELLED = "This occurrence was explicitly cancelled.";
    public static final String TEXT = "&6[Server] &eStopping in {remaining}. &f{reason}";
    public static final String FALLBACK = "[Server] Stopping in {remaining}. {reason}";
    public static final String EXPECTED_TEXT = "&6[Server] &eStopping in 1m 0s. &f" + REASON;
    public static final String EXPECTED_PLAIN = "[Server] Stopping in 1m 0s. " + REASON;
    public record Plan(String date, String time, long dueMillis, long warningMillis, long abortBeforeMillis) { }
    private WarningSupport() { }
    public static Path exchange() { return Path.of(System.getProperty("restartstudio.warningExchange")).toAbsolutePath(); }
    public static void require(boolean condition, String detail) { if (!condition) throw new IllegalStateException(detail); }
    public static String hash(Path path) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))); }
    public static <T> T read(String name, Class<T> type) throws Exception { return JSON.fromJson(Files.readString(exchange().resolve(name)), type); }
    public static void write(Path path, Object value) throws Exception {
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temp, JSON.toJson(value) + "\n");
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    public static Plan plan() {
        var due = Instant.now().plusSeconds(150).truncatedTo(ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
        long millis = due.toInstant().toEpochMilli();
        return new Plan(due.toLocalDate().toString(), due.format(DateTimeFormatter.ofPattern("HH:mm")), millis, millis - 60_000, millis - 20_000);
    }
    public static JsonObject snapshotState(StudioSnapshot value) {
        JsonObject result = new JsonObject();
        result.add("config", JSON.toJsonTree(value.config()));
        JsonObject pending = new JsonObject();
        for (var item : value.occurrences()) {
            JsonObject occurrence = JSON.toJsonTree(item).getAsJsonObject();
            occurrence.remove("remainingSeconds");
            pending.add(item.occurrenceId(), occurrence);
        }
        result.add("pending", pending);
        return result;
    }
    public static Map<String, Object> artifact() throws Exception {
        require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted-only driver.");
        var info = ModList.get().getModFileById("serverrestartstudio");
        require(info != null, "Production mod absent.");
        Path expected = Path.of(System.getProperty("restartstudio.expectedJar")).toRealPath();
        Path loaded = info.getFile().getFilePath().toRealPath();
        require(Files.isRegularFile(loaded) && loaded.toString().endsWith(".jar") && Files.isSameFile(expected, loaded), "Owning file must be the exact packaged candidate.");
        require(SHA.equals(hash(loaded)) && Files.size(loaded) == 114074, "Frozen beta.3 bytes differ.");
        String version = version("serverrestartstudio");
        require(version.equals("0.1.0-beta.3") && version("minecraft").equals("1.21.1")
                && version("neoforge").equals("21.1.249") && Runtime.version().feature() == 21, "Wrong product or runtime version.");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verified", true); result.put("sha256", SHA); result.put("version", version);
        result.put("loadedPath", loaded.toString()); result.put("expectedPath", expected.toString());
        result.put("bytes", Files.size(loaded)); result.put("sourceCommit", SOURCE_COMMIT); result.put("sourceRunId", SOURCE_RUN);
        result.put("harnessCommit", System.getenv("GITHUB_SHA")); result.put("testedRunId", System.getenv("GITHUB_RUN_ID"));
        result.put("minecraft", version("minecraft")); result.put("neoforge", version("neoforge"));
        result.put("javaRuntime", System.getProperty("java.runtime.version")); result.put("rebuilt", false);
        return result;
    }
    private static String version(String id) {
        return ModList.get().getMods().stream().filter(m -> m.getModId().equals(id)).findFirst().orElseThrow().getVersion().toString();
    }
}
