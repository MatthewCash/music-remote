package app.morphe.extension.music.patches.jam;

import java.nio.charset.StandardCharsets;

/** Bounded playback endpoint decoder. No local playback or transport side effects. */
public final class RemotePlayback {
    // Verified against the native 9.20.53 extension registry (cdoa / cdoy).
    private static final int WATCH = 48_687_757, PLAYLIST = 52_666_186;

    public static final class Target {
        public final String videoId, playlistId, params;
        public final Integer index;
        Target(String videoId, String playlistId, String params, Integer index) {
            this.videoId = videoId; this.playlistId = playlistId; this.params = params; this.index = index;
        }
    }

    public static boolean isPlayback(byte[] bytes) {
        if (bytes == null || bytes.length > 65536) return false;
        try { return QueueCommand.field(bytes, WATCH) != null || QueueCommand.field(bytes, PLAYLIST) != null; }
        catch (RuntimeException malformed) { return false; }
    }

    public static Target decode(byte[] bytes) {
        try {
            if (bytes == null || bytes.length > 65536) return null;
            byte[] watch = QueueCommand.field(bytes, WATCH), playlist = QueueCommand.field(bytes, PLAYLIST);
            if ((watch == null) == (playlist == null)) return null;
            byte[] body = watch != null ? watch : playlist;
            String video = watch == null ? null : text(body, 1, "[A-Za-z0-9_-]{11}");
            String list = text(body, watch != null ? 2 : 1, "[A-Za-z0-9_-]{1,256}");
            String params = text(body, watch != null ? 5 : 4, "[A-Za-z0-9_%=+/-]{0,2048}");
            Long index = (Long) QueueCommand.find(body, watch != null ? 3 : 2, 0);
            if (index != null && (index < 0 || index > Integer.MAX_VALUE)) return null;
            if (video == null && list == null) return null;
            return new Target(video, list, params, index == null ? null : index.intValue());
        } catch (RuntimeException malformed) { return null; }
    }

    private static String text(byte[] bytes, int field, String pattern) {
        byte[] value = QueueCommand.field(bytes, field);
        if (value == null) return null;
        String text = new String(value, StandardCharsets.US_ASCII);
        if (!text.matches(pattern)) throw new IllegalArgumentException("Invalid playback endpoint");
        return text;
    }

    private RemotePlayback() {}
}
