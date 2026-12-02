package dev.anya.restartstudio.compat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.neoforged.fml.ModList;

/** Shared JSON and owning-file verification for the new hosted compatibility drivers. */
public final class CompatSupport {
    public static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    public static final String FROZEN_SHA256 = "cb2030ec9c1900fbcdbc8ca3c1efaf8e26f36f6bc55debed3834d0bde9bd83f2";
    public static final String FROZEN_COMMIT = "5cc28b4fb07372bc7cfdee0e5b83d88a028e841c";
    public static final String FROZEN_NAME = "Server-Restart-Studio-1.21.1-neoforge-0.1.0-beta.1.jar";
    public static final String SERVERSTOPPER_SHA256 = "64c15c896bbcd7b8634fe27de8d1084d4095d9532d1fac455f4c8c2f6a320fac";

    private CompatSupport() { }

    public static Map<String, Object> production() {
        return Map.of("name", FROZEN_NAME, "commit", FROZEN_COMMIT, "runId", 46524178529L,
                "runUrl", "https://github.com/WeepingAngeIs/zServer-Restart-Studio/actions/runs/46524178529",
                "sha256", FROZEN_SHA256);
    }

    public static Map<String, Object> verifyArtifact() {
        return verifyMod("serverrestartstudio", "restartstudio.expectedJar", FROZEN_SHA256, "0.1.0-beta.1");
    }

    public static Map<String, Object> verifyServerStopper() {
        return verifyMod("serverstopper", "restartstudio.expectedServerStopper", SERVERSTOPPER_SHA256, "1.0.5");
    }

    private static Map<String, Object> verifyMod(String id, String property, String frozenHash, String expectedVersion) {
        try {
            String supplied = System.getProperty(property);
            require(supplied != null && !supplied.isBlank(), "Missing compatibility artifact property: " + property);
            Path expected = Path.of(supplied).toAbsolutePath().normalize();
            require(Files.isRegularFile(expected) && expected.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"),
                    "Expected compatibility artifact is not a regular JAR: " + expected);
            var info = ModList.get().getModFileById(id);
            require(info != null, "Required compatibility mod is absent from ModList: " + id);
            Path loaded = info.getFile().getFilePath();
            require(loaded != null && Files.isRegularFile(loaded)
                            && loaded.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"),
                    "Loader-selected " + id + " is not a regular packaged JAR: " + loaded);
            expected = expected.toRealPath();
            loaded = loaded.toRealPath();
            require(Files.isSameFile(expected, loaded), "Loader-selected " + id + " differs from the supplied artifact: " + loaded);
            String expectedHash = sha256(expected);
            String loadedHash = sha256(loaded);
            require(frozenHash.equals(expectedHash) && frozenHash.equals(loadedHash), "Frozen artifact SHA-256 mismatch for " + id);
            String version = info.getMods().stream().filter(mod -> mod.getModId().equals(id)).findFirst().orElseThrow().getVersion().toString();
            require(expectedVersion.equals(version), "Unexpected runtime version for " + id + ": " + version);
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("verified", true);
            result.put("modId", id);
            result.put("modVersion", version);
            result.put("expectedPath", expected.toString());
            result.put("loadedPath", loaded.toString());
            result.put("sha256", loadedHash);
            result.put("expectedSha256", expectedHash);
            result.put("frozenSha256", frozenHash);
            result.put("sizeBytes", Files.size(loaded));
            result.put("verification", "Loader owning file is the supplied regular JAR and matches the immutable compatibility target digest.");
            return Map.copyOf(result);
        } catch (IOException failure) {
            throw new IllegalStateException("Could not verify loader-selected artifact " + id, failure);
        }
    }

    public static Path exchange() {
        String configured = System.getProperty("restartstudio.compatExchange");
        require(configured != null && !configured.isBlank(), "Missing restartstudio.compatExchange");
        Path path = Path.of(configured);
        require(path.isAbsolute(), "Compatibility exchange directory must be absolute");
        return path.normalize();
    }

    public static String sha256(Path path) throws IOException {
        MessageDigest digest;
        try { digest = MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException failure) { throw new IllegalStateException("Java SHA-256 is unavailable", failure); }
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[16_384];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    /** Only compatibility evidence files use this method; production settings are never written. */
    public static void writeJson(Path target, Object value) throws IOException {
        Files.createDirectories(target.toAbsolutePath().getParent());
        Path temporary = target.resolveSibling(target.getFileName() + ".tmp");
        Files.writeString(temporary, GSON.toJson(value) + "\n", StandardCharsets.UTF_8);
        Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }

    public static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
