package app.morphe.extension.music.patches.jam;

import java.util.Arrays;

public final class MetadataHarness {
    private static void check(boolean value) { if (!value) throw new AssertionError("Metadata regression"); }
    public static void main(String[] args) {
        int[] padded = new int[480 * 360];
        Arrays.fill(padded, 0xff000000);
        for (int y = 45; y < 315; y++) Arrays.fill(padded, y * 480, (y + 1) * 480, 0xff987654);
        check(Arrays.equals(CoverCrop.bounds(480, 360, padded), new int[]{105, 45, 270, 270}));
        int[] hd = new int[1280 * 720]; Arrays.fill(hd, 0xff987654);
        check(Arrays.equals(CoverCrop.bounds(1280, 720, hd), new int[]{280, 0, 720, 720}));
        // Intentionally dark borders on genuine square cover art must not be removed.
        check(Arrays.equals(CoverCrop.bounds(400, 400, new int[160000]), new int[]{0, 0, 400, 400}));
        check(QueueCommand.watchVideo(RemoteBrowse.command("UCabcdef", "")) == null);
        check(!QueueCommand.isPlayback(RemoteBrowse.command("MPREb_album", "ggM%3D")));
        for (String id : new String[]{"https://evil.example", "", "../watch", "album?play=1"}) {
            boolean rejected = false;
            try { RemoteBrowse.command(id, ""); } catch (IllegalArgumentException expected) { rejected = true; }
            check(rejected);
        }
        System.out.println("PASS: padded covers crop correctly; square art is unchanged; browse commands cannot play audio");
    }
}
