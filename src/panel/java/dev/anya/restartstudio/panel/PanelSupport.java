package dev.anya.restartstudio.panel;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import net.neoforged.fml.ModList;

public final class PanelSupport {
    public static final Gson JSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private PanelSupport() { }
    public static Path exchange() { return Path.of(System.getProperty("restartstudio.panelExchange")).toAbsolutePath(); }
    public static void require(boolean condition, String detail) { if (!condition) throw new IllegalStateException(detail); }
    public static String hash(Path path) throws Exception { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))); }
    public static void write(Path path, Object value) throws Exception {
        Files.createDirectories(path.toAbsolutePath().getParent());
        Path temp = path.resolveSibling(path.getFileName() + ".tmp");
        Files.writeString(temp, JSON.toJson(value) + "\n");
        Files.move(temp, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    public static Map<String, Object> artifact() throws Exception {
        require("true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted-only driver.");
        var info = ModList.get().getModFileById("serverrestartstudio");
        require(info != null, "Production mod absent.");
        Path expected = Path.of(System.getProperty("restartstudio.expectedJar")).toRealPath();
        Path loaded = info.getFile().getFilePath().toRealPath();
        require(Files.isRegularFile(loaded) && loaded.toString().endsWith(".jar") && Files.isSameFile(expected, loaded), "Owning file must be the packaged candidate.");
        String sha = hash(loaded);
        require(sha.equals(System.getProperty("restartstudio.expectedSha")), "Candidate digest differs.");
        String version = info.getMods().stream().filter(m -> m.getModId().equals("serverrestartstudio")).findFirst().orElseThrow().getVersion().toString();
        require(version.equals("0.1.0-beta.3"), "Wrong candidate version.");
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("verified", true); result.put("sha256", sha); result.put("version", version);
        result.put("loadedPath", loaded.toString()); result.put("expectedPath", expected.toString());
        result.put("bytes", Files.size(loaded)); result.put("commit", System.getenv("GITHUB_SHA"));
        result.put("runId", System.getenv("GITHUB_RUN_ID"));
        result.put("candidateBuildCommit", System.getProperty("restartstudio.buildCommit"));
        result.put("candidateBuildRun", System.getProperty("restartstudio.buildRun"));
        String minecraft = ModList.get().getMods().stream().filter(m -> m.getModId().equals("minecraft")).findFirst().orElseThrow().getVersion().toString();
        String neoforge = ModList.get().getMods().stream().filter(m -> m.getModId().equals("neoforge")).findFirst().orElseThrow().getVersion().toString();
        require(minecraft.equals("1.21.1") && neoforge.equals("21.1.249") && Runtime.version().feature() == 21, "Wrong runtime.");
        result.put("minecraft", minecraft); result.put("neoforge", neoforge); result.put("javaRuntime", System.getProperty("java.runtime.version"));
        return result;
    }
}
