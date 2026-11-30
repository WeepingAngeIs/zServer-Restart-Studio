package dev.anya.restartstudio.net;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import dev.anya.restartstudio.RestartStudio;
import dev.anya.restartstudio.server.StudioService;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

public final class StudioNetwork {
    public static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    public static Consumer<StudioSnapshot> clientSnapshot = ignored -> { };
    public static Consumer<AnnouncementPayload> clientAnnouncement = ignored -> { };
    private static final int MAX_REQUEST_BYTES = 28_000;
    private static final Map<UUID, Long> LAST_REQUEST = new HashMap<>();
    private static final Map<UUID, Long> LAST_NOTICE = new HashMap<>();
    private StudioNetwork() { }

    private static <T extends CustomPacketPayload> CustomPacketPayload.Type<T> type(String name) {
        return new CustomPacketPayload.Type<>(ResourceLocation.fromNamespaceAndPath(RestartStudio.ID, name));
    }
    public record RequestPayload(String action, String json, String key, int number, long revision) implements CustomPacketPayload {
        public static final Type<RequestPayload> TYPE = StudioNetwork.type("request");
        public static final StreamCodec<RegistryFriendlyByteBuf, RequestPayload> CODEC = StreamCodec.of((b,p) -> {
            b.writeUtf(p.action, 16); b.writeByteArray(p.json.getBytes(StandardCharsets.UTF_8));
            b.writeUtf(p.key, 256); b.writeVarInt(p.number); b.writeVarLong(p.revision);
        }, b -> new RequestPayload(b.readUtf(16), new String(b.readByteArray(MAX_REQUEST_BYTES), StandardCharsets.UTF_8),
                b.readUtf(256), b.readVarInt(), b.readVarLong()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
    public record SnapshotPayload(String json) implements CustomPacketPayload {
        public static final Type<SnapshotPayload> TYPE = StudioNetwork.type("snapshot");
        public static final StreamCodec<RegistryFriendlyByteBuf, SnapshotPayload> CODEC = StreamCodec.of(
                (b,p) -> b.writeUtf(p.json, 120_000), b -> new SnapshotPayload(b.readUtf(120_000)));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }
    public record AnnouncementPayload(String text, String fallback, boolean preview) implements CustomPacketPayload {
        public static final Type<AnnouncementPayload> TYPE = StudioNetwork.type("announcement");
        public static final StreamCodec<RegistryFriendlyByteBuf, AnnouncementPayload> CODEC = StreamCodec.of(
                (b,p) -> { b.writeUtf(p.text, 4096); b.writeUtf(p.fallback, 4096); b.writeBoolean(p.preview); },
                b -> new AnnouncementPayload(b.readUtf(4096), b.readUtf(4096), b.readBoolean()));
        @Override public Type<? extends CustomPacketPayload> type() { return TYPE; }
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        var registrar = event.registrar("1").optional();
        registrar.playToServer(RequestPayload.TYPE, RequestPayload.CODEC, (p,c) -> {
            if (!(c.player() instanceof ServerPlayer player)) return;
            long now = System.nanoTime();
            Long previous = LAST_REQUEST.get(player.getUUID());
            if (previous != null && now - previous < 250_000_000L) {
                Long notice = LAST_NOTICE.get(player.getUUID());
                if (StudioService.authorized(player) && (notice == null || now - notice >= 1_000_000_000L)) {
                    LAST_NOTICE.put(player.getUUID(), now);
                    StudioService.feedback(player, "Please wait a moment before trying again.", true);
                }
                return;
            }
            LAST_REQUEST.put(player.getUUID(), now);
            // Rechecked before parsing, looking up settings, or accepting any action.
            if (!StudioService.authorized(player)) { StudioService.deny(player); return; }
            StudioService.request(player, p);
        });
        registrar.playToClient(SnapshotPayload.TYPE, SnapshotPayload.CODEC,
                (p,c) -> clientSnapshot.accept(GSON.fromJson(p.json, StudioSnapshot.class)));
        registrar.playToClient(AnnouncementPayload.TYPE, AnnouncementPayload.CODEC,
                (p,c) -> clientAnnouncement.accept(p));
    }

    public static void sendRequest(String action, String json, String key, int number, long revision) {
        validateJson(json);
        PacketDistributor.sendToServer(new RequestPayload(action, json, key, number, revision));
    }
    public static void validateJson(String json) {
        if (json == null || json.getBytes(StandardCharsets.UTF_8).length > MAX_REQUEST_BYTES)
            throw new IllegalArgumentException("The settings exceed the 28 KB request limit.");
        int depth = 0; boolean quoted = false, escape = false;
        for (int i = 0; i < json.length(); i++) {
            char ch = json.charAt(i);
            if (escape) { escape = false; continue; }
            if (quoted && ch == '\\') { escape = true; continue; }
            if (ch == '"') { quoted = !quoted; continue; }
            if (!quoted && (ch == '[' || ch == '{') && ++depth > 12)
                throw new IllegalArgumentException("The settings structure is too deeply nested.");
            if (!quoted && (ch == ']' || ch == '}')) depth--;
        }
    }
    public static void snapshot(ServerPlayer player, StudioSnapshot value) {
        if (player.connection != null && player.connection.hasChannel(SnapshotPayload.TYPE))
            PacketDistributor.sendToPlayer(player, new SnapshotPayload(GSON.toJson(value)));
    }
    public static void announcement(ServerPlayer player, AnnouncementPayload value) {
        if (player.connection != null && player.connection.hasChannel(AnnouncementPayload.TYPE))
            PacketDistributor.sendToPlayer(player, value);
    }
    public static boolean companion(ServerPlayer player) {
        return player.connection != null && player.connection.hasChannel(SnapshotPayload.TYPE)
                && player.connection.hasChannel(AnnouncementPayload.TYPE);
    }
    public static void logout(PlayerEvent.PlayerLoggedOutEvent event) {
        LAST_REQUEST.remove(event.getEntity().getUUID()); LAST_NOTICE.remove(event.getEntity().getUUID());
    }
    public static void clear() { LAST_REQUEST.clear(); LAST_NOTICE.clear(); }
}
