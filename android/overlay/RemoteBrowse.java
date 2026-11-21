package app.morphe.extension.music.patches.jam;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

/** Restricted native browse command: no watch, playback, URL or arbitrary endpoint payload. */
public final class RemoteBrowse {
    public static byte[] command(String id, String params) {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,256}") || params == null || !params.matches("[A-Za-z0-9_%=-]{0,2048}"))
            throw new IllegalArgumentException("Invalid browse endpoint");
        ByteArrayOutputStream browse = new ByteArrayOutputStream(), endpoint = new ByteArrayOutputStream();
        text(browse, 2, id);
        if (!params.isEmpty()) text(browse, 3, params);
        field(endpoint, 48687626, browse.toByteArray());
        return endpoint.toByteArray();
    }
    private static void text(ByteArrayOutputStream out, int field, String value) { field(out, field, value.getBytes(StandardCharsets.UTF_8)); }
    private static void field(ByteArrayOutputStream out, int field, byte[] data) {
        number(out, ((long) field << 3) | 2); number(out, data.length); out.write(data, 0, data.length);
    }
    private static void number(ByteArrayOutputStream out, long value) {
        while ((value & ~127L) != 0) { out.write(((int) value & 127) | 128); value >>>= 7; }
        out.write((int) value);
    }
    private RemoteBrowse() {}
}
