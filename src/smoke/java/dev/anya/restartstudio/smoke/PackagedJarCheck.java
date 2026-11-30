package dev.anya.restartstudio.smoke;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.neoforged.fml.ModList;

/** Hosted-only proof that the loader selected the exact production JAR built for delivery. */
public final class PackagedJarCheck {
    private static final String MOD_ID = "serverrestartstudio";

    private PackagedJarCheck() { }

    /**
     * Verifies the loader's owning mod file, not just a file found in build/libs.
     * Returns JSON-friendly evidence for both the real client and dedicated server.
     */
    public static Map<String, Object> verify() {
        try {
            String configured = System.getProperty("restartstudio.expectedJar");
            require(configured != null && !configured.isBlank(), "Missing restartstudio.expectedJar test property");
            Path expected = Path.of(configured).toAbsolutePath().normalize();
            require(Files.isRegularFile(expected), "Expected production artifact is not a regular JAR file: " + expected);
            require(expected.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"), "Expected production artifact does not end in .jar");

            var owningInfo = ModList.get().getModFileById(MOD_ID);
            require(owningInfo != null, "Production Studio mod is not registered in the runtime ModList");
            Path loaded = owningInfo.getFile().getFilePath();
            require(loaded != null && Files.isRegularFile(loaded), "Loaded Studio mod is not a regular packaged JAR: " + loaded);
            require(loaded.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".jar"), "Loaded Studio mod is a directory or non-JAR artifact");
            loaded = loaded.toRealPath();
            expected = expected.toRealPath();
            require(Files.isSameFile(expected, loaded), "Runtime Studio mod file differs from the built production JAR: " + loaded);

            String expectedSha256 = sha256(expected);
            String loadedSha256 = sha256(loaded);
            require(expectedSha256.equals(loadedSha256), "Loaded production JAR digest differs from the expected artifact");
            Map<String, Object> result = new LinkedHashMap<>();
            result.put("verified", true);
            result.put("modId", MOD_ID);
            result.put("modVersion", owningInfo.getMods().stream().filter(info -> info.getModId().equals(MOD_ID))
                    .findFirst().orElseThrow().getVersion().toString());
            result.put("expectedPath", expected.toString());
            result.put("loadedPath", loaded.toString());
            result.put("expectedSha256", expectedSha256);
            result.put("sha256", loadedSha256);
            result.put("sizeBytes", Files.size(loaded));
            result.put("verification", "ModList owning file is a regular JAR, is the expected built artifact, and has the recorded SHA-256.");
            return Map.copyOf(result);
        } catch (IOException | NoSuchAlgorithmException failure) {
            throw new IllegalStateException("Could not verify the exact packaged production JAR", failure);
        }
    }

    private static String sha256(Path path) throws IOException, NoSuchAlgorithmException {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (var input = Files.newInputStream(path)) {
            byte[] buffer = new byte[16_384];
            int count;
            while ((count = input.read(buffer)) != -1) digest.update(buffer, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    private static void require(boolean condition, String message) {
        if (!condition) throw new IllegalStateException(message);
    }
}
