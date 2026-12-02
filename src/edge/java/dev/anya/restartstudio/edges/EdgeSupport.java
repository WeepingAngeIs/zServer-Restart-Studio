package dev.anya.restartstudio.edges;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.anya.restartstudio.core.StudioConfig;
import dev.anya.restartstudio.net.StudioSnapshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.neoforged.fml.ModList;

public final class EdgeSupport {
    public static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    public static final String SHA = "9714823652a16895a932879319809e328ba3cc46d422f25e701679596101c51a";
    public static final String SOURCE_COMMIT = "2ce40d01e4f31e0cdec1e7a56807d41e54483867";
    public static final long SOURCE_RUN = 46835673669L;
    public static final String ZONE = "Asia/Kathmandu";
    public static final String ONCE = "Offline one-off", DAILY = "Offline daily", WEEKLY = "Offline weekly", SURVIVOR = "Deferred survivor";
    public record Plan(String zone, String date, String time, int weekday, long dueMillis,
                       long nextDailyMillis, long nextWeeklyMillis, long deferredMillis) { }
    public record ClientBaseline(StudioConfig config, List<StudioSnapshot.Occurrence> occurrences) { }
    private EdgeSupport() { }
    public static String phase() {
        String value = System.getProperty("restartstudio.edgePhase");
        require(List.of("initial", "resume").contains(value), "Unknown edge phase.");
        return value;
    }
    public static Path exchange() { return Path.of(System.getProperty("restartstudio.edgeExchange")).toAbsolutePath(); }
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
        // A real wall-clock deadline, entered through native fields. No fake
        // Clock, engine tick override, system-time edit, or persisted-state edit.
        var due = Instant.now().plusSeconds(180).truncatedTo(ChronoUnit.MINUTES).atZone(ZoneId.of(ZONE));
        return new Plan(ZONE, due.toLocalDate().toString(), due.format(DateTimeFormatter.ofPattern("HH:mm")),
                due.getDayOfWeek().getValue(), due.toInstant().toEpochMilli(),
                due.plusDays(1).toInstant().toEpochMilli(), due.plusWeeks(1).toInstant().toEpochMilli(),
                due.plusMinutes(10).toInstant().toEpochMilli());
    }
    public static Map<String, Object> artifact() throws Exception {
        require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted-only driver.");
        var info = ModList.get().getModFileById("serverrestartstudio");
        require(info != null, "Production mod absent.");
        Path expected = Path.of(System.getProperty("restartstudio.expectedJar")).toRealPath();
        Path loaded = info.getFile().getFilePath().toRealPath();
        require(Files.isRegularFile(loaded) && loaded.toString().endsWith(".jar") && Files.isSameFile(expected, loaded), "Owning file must be the frozen packaged candidate.");
        require(SHA.equals(hash(loaded)) && Files.size(loaded) == 111985, "Frozen beta.2 bytes differ.");
        String version = info.getMods().stream().filter(m -> m.getModId().equals("serverrestartstudio")).findFirst().orElseThrow().getVersion().toString();
        require(version.equals("0.1.0-beta.2"), "Wrong candidate version.");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verified", true); result.put("sha256", SHA); result.put("version", version);
        result.put("loadedPath", loaded.toString()); result.put("expectedPath", expected.toString());
        result.put("bytes", Files.size(loaded)); result.put("sourceCommit", SOURCE_COMMIT); result.put("sourceRunId", SOURCE_RUN);
        result.put("harnessCommit", System.getenv("GITHUB_SHA")); result.put("testedRunId", System.getenv("GITHUB_RUN_ID"));
        result.put("rebuilt", false);
        return result;
    }
}
