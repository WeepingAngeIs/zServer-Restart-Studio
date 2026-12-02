package dev.anya.restartstudio.limits;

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
import java.util.List;
import java.util.Map;
import net.neoforged.fml.ModList;

public final class LimitSupport {
    public static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    public static final String SHA = "9714823652a16895a932879319809e328ba3cc46d422f25e701679596101c51a";
    public static final String SOURCE_COMMIT = "2ce40d01e4f31e0cdec1e7a56807d41e54483867";
    public static final long SOURCE_RUN = 46835673669L;
    public static final String BUDGET = "Minute budget", ACTIONS = "Action count";
    public static final String REJECTED = "This occurrence has reached its approved deferral limit.";
    public static final String ACCEPTED = "Occurrence deferred within its limits.";
    public record Plan(String date, String time, long dueMillis) { }
    public record Case(int number, String name, String target, int requestMinutes, boolean accepted,
                       int totalMinutes, int totalActions, String scope) { }
    public static final List<Case> CASES = List.of(
            new Case(1, "budget-first", BUDGET, 2, true, 2, 1,
                    "Native two-minute deferral uses one of two actions and two of three allowed minutes."),
            new Case(2, "budget-rejection", BUDGET, 2, false, 2, 1,
                    "Two more minutes exceed the remaining one minute while an action remains; server rejection must preserve both occurrences."),
            new Case(3, "budget-exact-recovery", BUDGET, 1, true, 3, 2,
                    "After rejection, one minute exactly fills the budget; the rejected request must not have consumed the remaining action."),
            new Case(4, "actions-first", ACTIONS, 1, true, 1, 1,
                    "Separate occurrence receives one minute in one native action; the budget-limited occurrence remains unchanged."),
            new Case(5, "actions-second", ACTIONS, 1, true, 2, 2,
                    "Second native action reaches the action cap while one minute of budget remains."),
            new Case(6, "actions-rejection", ACTIONS, 1, false, 2, 2,
                    "Third action is rejected although its one minute would exactly fit the remaining budget; no deadline or counter changes."));
    private LimitSupport() { }
    public static Path exchange() { return Path.of(System.getProperty("restartstudio.limitExchange")).toAbsolutePath(); }
    public static String key(Case value) { return String.format("%02d-%s", value.number(), value.name()); }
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
        var due = Instant.now().plusSeconds(900).truncatedTo(ChronoUnit.MINUTES).atOffset(ZoneOffset.UTC);
        return new Plan(due.toLocalDate().toString(), due.format(DateTimeFormatter.ofPattern("HH:mm")), due.toInstant().toEpochMilli());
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
        require(Files.isRegularFile(loaded) && loaded.toString().endsWith(".jar") && Files.isSameFile(expected, loaded), "Owning file must be the frozen packaged candidate.");
        require(SHA.equals(hash(loaded)) && Files.size(loaded) == 111985, "Frozen beta.2 bytes differ.");
        String version = version("serverrestartstudio");
        require(version.equals("0.1.0-beta.2") && version("minecraft").equals("1.21.1")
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
