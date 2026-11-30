package dev.anya.restartstudio.core;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.HashSet;
import java.util.UUID;

/** Atomic state replacement; failed loads never silently reset an installed scheduler. */
public final class FileStateStore implements SchedulerStore {
    public static final int MAX_BYTES = 262144;
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private final Path path;

    public FileStateStore(Path path) { this.path = path.toAbsolutePath().normalize(); }
    public Path path() { return path; }

    @Override
    public PersistentState load() throws IOException {
        if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) return null;
        if (Files.isSymbolicLink(path) || !Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
            throw new IOException("Scheduler state must be a regular file: " + path.getFileName());
        }
        if (Files.size(path) > MAX_BYTES) throw new IOException("Scheduler state exceeds " + MAX_BYTES + " bytes.");
        byte[] bytes;
        try (var input = Files.newInputStream(path)) {
            bytes = input.readNBytes(MAX_BYTES + 1);
        }
        if (bytes.length > MAX_BYTES) throw new IOException("Scheduler state exceeds " + MAX_BYTES + " bytes.");
        try {
            String json = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            JsonObject object;
            try (JsonReader reader = new JsonReader(new StringReader(json))) {
                reader.setLenient(false);
                object = readStrict(reader, 0).getAsJsonObject();
                if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Trailing data in scheduler state.");
            }
            requireKeys(object, List.of("schema", "config", "highWaterMillis", "pausedReason", "shutdownGuard", "pending", "consumedThrough", "history"));
            JsonObject config = object.getAsJsonObject("config");
            requireKeys(config, List.of("schema", "revision", "enabled", "zoneId", "warningSeconds", "maxDeferralMinutes", "maxDeferrals", "allowCancel", "warningMessage", "warningFallback", "finalMessage", "finalFallback", "schedules"));
            PersistentState result = GSON.fromJson(object, PersistentState.class);
            result.validate();
            return result;
        } catch (RuntimeException exception) {
            throw new IOException("Scheduler state is invalid; it was left untouched. Restore a known-good state before reloading.", exception);
        }
    }

    /** Gson's convenient tree parser permits lenient input; persisted authority uses strict JSON. */
    private static JsonElement readStrict(JsonReader reader, int depth) throws IOException {
        if (depth > 24) throw new IOException("Scheduler JSON is nested too deeply.");
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                reader.beginObject();
                JsonObject object = new JsonObject();
                HashSet<String> names = new HashSet<>();
                while (reader.hasNext()) {
                    String name = reader.nextName();
                    if (!names.add(name)) throw new IOException("Duplicate scheduler state field: " + name);
                    object.add(name, readStrict(reader, depth + 1));
                }
                reader.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                reader.beginArray();
                JsonArray array = new JsonArray();
                while (reader.hasNext()) array.add(readStrict(reader, depth + 1));
                reader.endArray();
                yield array;
            }
            case STRING -> new JsonPrimitive(reader.nextString());
            case NUMBER -> new JsonPrimitive(new BigDecimal(reader.nextString()));
            case BOOLEAN -> new JsonPrimitive(reader.nextBoolean());
            case NULL -> {
                reader.nextNull();
                yield JsonNull.INSTANCE;
            }
            default -> throw new IOException("Unexpected JSON token in scheduler state.");
        };
    }

    private static void requireKeys(JsonObject object, List<String> names) {
        if (object == null) throw new IllegalArgumentException("Missing JSON object.");
        for (String name : names) {
            if (!object.has(name) || object.get(name).isJsonNull()) throw new IllegalArgumentException("Missing state field: " + name);
        }
    }

    @Override
    public void save(PersistentState state) throws IOException {
        try {
            state.validate();
        } catch (RuntimeException exception) {
            throw new IOException("Refusing to save invalid scheduler state.", exception);
        }
        byte[] bytes = GSON.toJson(state).getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_BYTES) throw new IOException("Scheduler state exceeds " + MAX_BYTES + " bytes.");
        Path parent = path.getParent();
        Files.createDirectories(parent);
        if (Files.isSymbolicLink(path)) throw new IOException("Refusing to replace a symbolic-link scheduler state.");
        Path temporary = parent.resolve("." + path.getFileName() + "." + UUID.randomUUID() + ".tmp");
        try {
            try (FileChannel output = FileChannel.open(temporary, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) output.write(buffer);
                output.force(true);
            }
            // No non-atomic fallback: unsupported filesystems inhibit scheduling instead.
            Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            // Linux supports directory fsync. Some Windows providers cannot open directories;
            // file fsync + atomic rename remain the available guarantee on those providers.
            try (FileChannel directory = FileChannel.open(parent, StandardOpenOption.READ)) {
                directory.force(true);
            } catch (java.nio.file.AccessDeniedException | UnsupportedOperationException ignored) {
                // No non-atomic writes or recovery resets are attempted.
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
