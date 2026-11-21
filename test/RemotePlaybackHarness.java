package app.morphe.extension.music.patches.jam;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;

public final class RemotePlaybackHarness {
    private static final int WATCH = 48687757, PLAYLIST = 52666186;
    private static void check(boolean ok) { if (!ok) throw new AssertionError("Playback endpoint regression"); }
    private static byte[] join(byte[]... parts) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        for (byte[] p : parts) out.write(p, 0, p.length);
        return out.toByteArray();
    }
    private static byte[] number(long n) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        while ((n & ~127L) != 0) { out.write((int) (n & 127) | 128); n >>>= 7; }
        out.write((int) n); return out.toByteArray();
    }
    private static byte[] field(int n, byte[] bytes) { return join(number(((long)n << 3) | 2), number(bytes.length), bytes); }
    private static byte[] text(int n, String value) { return field(n, value.getBytes(StandardCharsets.US_ASCII)); }
    private static byte[] integer(int n, long value) { return join(number((long)n << 3), number(value)); }
    public static void main(String[] args) {
        byte[] playlist = field(PLAYLIST, join(text(1, "PLplaylist_123"), integer(2, 3), text(4, "wAEB8gEC%3D")));
        RemotePlayback.Target target = RemotePlayback.decode(playlist);
        check(target != null && target.videoId == null && target.playlistId.equals("PLplaylist_123"));
        check(target.index == 3 && target.params.equals("wAEB8gEC%3D"));
        check(RemotePlayback.isPlayback(playlist));
        target = RemotePlayback.decode(field(WATCH, join(text(1, "abcdefghij1"), text(2, "PLplaylist_123"), integer(3, 0), text(5, "wAEB"))));
        check(target != null && target.videoId.equals("abcdefghij1") && target.playlistId.equals("PLplaylist_123"));
        check(target.index == 0 && target.params.equals("wAEB"));
        target = RemotePlayback.decode(field(WATCH, text(2, "OLAK5uy_album")));
        check(target != null && target.videoId == null && target.playlistId.equals("OLAK5uy_album"));
        target = RemotePlayback.decode(QueueCommand.watch("abcdefghij1"));
        check(target != null && target.videoId.equals("abcdefghij1") && target.playlistId == null && target.index == null);
        for (byte[] bad : new byte[][] {
            null, new byte[65537], new byte[]{10, 127}, field(PLAYLIST, new byte[0]),
            field(PLAYLIST, text(1, "https://evil.example")),
            field(PLAYLIST, join(text(1, "PL123"), text(1, "PL456"))),
            field(PLAYLIST, join(text(1, "PL123"), text(2, "wrong-wire-type"))),
            field(PLAYLIST, join(text(1, "PL123"), integer(2, -1))),
            field(PLAYLIST, join(text(1, "PL123"), integer(2, 4294967296L))),
            field(PLAYLIST, join(text(1, "PL123"), text(4, "x".repeat(2049)))),
            field(WATCH, join(text(1, "invalid"), text(2, "PL123"))),
            join(playlist, playlist), join(playlist, QueueCommand.watch("abcdefghij1")),
        }) check(RemotePlayback.decode(bad) == null);
        check(!RemotePlayback.isPlayback(text(123, "not playback")));
        System.out.println("PASS: playlist/song context decoded strictly; malformed requests rejected");
    }
}
