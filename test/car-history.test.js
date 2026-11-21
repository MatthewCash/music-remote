import test from 'node:test';
import { execFileSync } from 'node:child_process';
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

test('car auto-save ranks music from account history of any age, dedupes, and rejects unclassified videos', () => {
  const dir = mkdtempSync(join(tmpdir(), 'car-history-'));
  try {
    const harness = join(dir, 'HistoryHarness.java');
    writeFileSync(harness, `package app.morphe.extension.music.patches.jam;
      import java.time.Instant;
      import java.util.List;
      public final class HistoryHarness {
        public static void main(String[] args) {
          CarHistory h = new CarHistory(Instant.parse("2026-11-17T00:00:00Z").getEpochSecond());
          h.add("https://music.youtube.com/watch?v=AAAAAAAAAAA", "YouTube", "2024-01-01T00:00:00Z");
          h.add("https://www.youtube.com/watch?v=BBBBBBBBBBB&list=RD", "YouTube Music", "2026-10-24T00:00:00Z");
          h.add("https://music.youtube.com/watch?v=BBBBBBBBBBB", "YouTube", "2026-11-10T01:00:00Z");
          h.add("https://music.youtube.com/watch?v=CCCCCCCCCCC", "YouTube", "2026-11-16T00:00:00Z");
          h.add("https://www.youtube.com/watch?v=DDDDDDDDDDD", "YouTube", "2026-11-16T00:00:00Z");
          h.add("https://music.youtube.com.evil.test/watch?v=EEEEEEEEEEE", "YouTube Music", "2026-11-16T00:00:00Z");
          h.add("https://music.youtube.com/watch?v=../tracks", "YouTube Music", "2026-11-16T00:00:00Z");
          h.add("https://music.youtube.com/watch?v=FFFFFFFFFFF", "YouTube", "bad date");
          if (!h.ranked().equals(List.of("BBBBBBBBBBB", "CCCCCCCCCCC", "AAAAAAAAAAA"))) {
            throw new AssertionError(h.ranked());
          }
          Instant now = Instant.parse("2026-11-17T00:00:00Z");
          CarHistory large = new CarHistory(now.getEpochSecond());
          for (int i = 0; i < 3000; i++) {
            String id = String.format(java.util.Locale.ROOT, "x%010d", i);
            large.add("https://music.youtube.com/watch?v=" + id, "YouTube Music",
                now.minusSeconds((i < 1500 ? 1 : 120) * 86400L + i).toString());
          }
          String replay = "https://music.youtube.com/watch?v=REPLAYTESTX";
          for (int i = 1; i < 30; i++) large.add(replay, "YouTube Music", now.minusSeconds(i).toString());
          large.add("https://music.youtube.com/watch?v=REALFAVORIT", "YouTube Music", now.minusSeconds(2 * 86400L).toString());
          large.add("https://music.youtube.com/watch?v=REALFAVORIT", "YouTube Music", now.minusSeconds(3 * 86400L).toString());
          List<String> ranked = large.ranked();
          if (!ranked.get(0).equals("REALFAVORIT") || !ranked.get(1).equals("REPLAYTESTX")
              || !ranked.get(3).equals("x0000001500") || ranked.size() != 3002
              || new java.util.HashSet<>(ranked.subList(0, CarHistory.TARGET)).size() != CarHistory.TARGET
              || CarHistory.SCAN_TARGET <= CarHistory.TARGET) throw new AssertionError("wrong offline mix");
          long ms = now.toEpochMilli();
          long day = CarHistory.ROTATION_DAY_MS;
          if (!CarHistory.stale(ms, ms - 90 * day, 0)
              || CarHistory.stale(ms, ms - 100 * day, ms - day)
              || CarHistory.stale(ms, ms - day, 0)
              || !CarHistory.canRotate(ms, ms - 7 * day, true, false)
              || CarHistory.canRotate(ms, ms - 7 * day + 1, true, false)
              || CarHistory.canRotate(ms, 0, false, false)
              || CarHistory.canRotate(ms, 0, true, true)) throw new AssertionError("unsafe rotation timing");
        }
      }`);
    execFileSync('javac', ['-d', dir, 'android/overlay/CarHistory.java', harness]);
    execFileSync('java', ['-cp', dir, 'app.morphe.extension.music.patches.jam.HistoryHarness']);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});

test('native browse parser retains track order and ignores unrelated strings and malformed payloads', () => {
  const dir = mkdtempSync(join(tmpdir(), 'car-browse-'));
  try {
    const harness = join(dir, 'BrowseHarness.java');
    writeFileSync(harness, `package app.morphe.extension.music.patches.jam;
      import java.io.ByteArrayOutputStream;
      import java.nio.charset.StandardCharsets;
      import java.util.List;
      public final class BrowseHarness {
        static void integer(ByteArrayOutputStream out, long n) {
          while (n >= 128) { out.write((int)n | 128); n >>>= 7; }
          out.write((int)n);
        }
        static byte[] field(int id, byte[] bytes) {
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          integer(out, ((long)id << 3) | 2); integer(out, bytes.length); out.writeBytes(bytes);
          return out.toByteArray();
        }
        static byte[] track(String id) {
          return field(5, field(48687757, field(1, id.getBytes(StandardCharsets.US_ASCII))));
        }
        static byte[] typedTrack(String id, int type) {
          ByteArrayOutputStream endpoint = new ByteArrayOutputStream();
          endpoint.writeBytes(field(1, id.getBytes(StandardCharsets.US_ASCII)));
          endpoint.writeBytes(field(136656028, field(136657325, new byte[]{16, (byte) type})));
          return field(5, field(48687757, endpoint.toByteArray()));
        }
        public static void main(String[] args) {
          ByteArrayOutputStream home = new ByteArrayOutputStream();
          home.writeBytes(typedTrack("AAAAAAAAAAA", 1));
          home.writeBytes(typedTrack("BBBBBBBBBBB", 8));
          home.writeBytes(track("CCCCCCCCCCC"));
          home.writeBytes(typedTrack("DDDDDDDDDDD", 2));
          ByteArrayOutputStream alternative = new ByteArrayOutputStream();
          alternative.writeBytes(field(10, new byte[]{48, 5}));
          alternative.writeBytes(field(1, "EEEEEEEEEEE".getBytes(StandardCharsets.US_ASCII)));
          home.writeBytes(field(5, field(57703777, alternative.toByteArray())));
          home.writeBytes(typedTrack("AAAAAAAAAAA", 1));
          if (!List.copyOf(CarBrowseData.suggestedSongs(home.toByteArray())).equals(List.of("AAAAAAAAAAA", "DDDDDDDDDDD", "EEEEEEEEEEE")))
            throw new AssertionError("Home must pick classified songs only, in feed order");
          ByteArrayOutputStream out = new ByteArrayOutputStream();
          out.writeBytes(track("AAAAAAAAAAA"));
          out.writeBytes(track("BBBBBBBBBBB"));
          out.writeBytes(track("AAAAAAAAAAA"));
          out.writeBytes(field(1, "CCCCCCCCCCC".getBytes(StandardCharsets.US_ASCII)));
          out.write(10); out.write(127);
          if (!List.copyOf(CarBrowseData.tracks(out.toByteArray())).equals(List.of("AAAAAAAAAAA", "BBBBBBBBBBB")))
            throw new AssertionError("wrong track IDs");
          ByteArrayOutputStream shelf = new ByteArrayOutputStream();
          shelf.writeBytes(track("AAAAAAAAAAA"));
          shelf.writeBytes(track("BBBBBBBBBBB"));
          shelf.writeBytes(field(7, "Native shelf title".getBytes(StandardCharsets.UTF_8)));
          byte[] result = CarBrowseData.filterElements(shelf.toByteArray(), java.util.Set.of("BBBBBBBBBBB"));
          if (!CarBrowseData.tracks(result).equals(java.util.Set.of("BBBBBBBBBBB"))
              || !new String(result, StandardCharsets.UTF_8).contains("Native shelf title"))
            throw new AssertionError("filter did not preserve the saved native tile and shelf title");
          ByteArrayOutputStream mixed = new ByteArrayOutputStream();
          mixed.writeBytes(field(2, track("AAAAAAAAAAA")));
          mixed.writeBytes(field(3, track("BBBBBBBBBBB")));
          mixed.writeBytes(field(7, "Another native shelf title".getBytes(StandardCharsets.UTF_8)));
          byte[] mixedResult = CarBrowseData.filterElements(mixed.toByteArray(), java.util.Set.of("BBBBBBBBBBB"));
          if (!CarBrowseData.tracks(mixedResult).equals(java.util.Set.of("BBBBBBBBBBB"))
              || !new String(mixedResult, StandardCharsets.UTF_8).contains("Another native shelf title"))
            throw new AssertionError("mixed-field shelf lost its saved tile or header");
          ByteArrayOutputStream covers = new ByteArrayOutputStream();
          covers.writeBytes(field(2, "https://i.ytimg.com/vi/BBBBBBBBBBB/hqdefault.jpg".getBytes(StandardCharsets.UTF_8)));
          covers.writeBytes(field(2, "https://i.ytimg.com/vi/AAAAAAAAAAA/hqdefault.jpg".getBytes(StandardCharsets.UTF_8)));
          byte[] local = CarBrowseData.localArtwork(field(3, covers.toByteArray()),
              java.util.Map.of("BBBBBBBBBBB", "file:///covers/BBBBBBBBBBB.jpg"));
          String coverData = new String(local, StandardCharsets.UTF_8);
          if (!coverData.contains("file:///covers/BBBBBBBBBBB.jpg") || !coverData.contains("/vi/AAAAAAAAAAA/")
              || coverData.contains("/vi/BBBBBBBBBBB/")) throw new AssertionError("incorrect cover rewrite");
          ByteArrayOutputStream tile = new ByteArrayOutputStream();
          tile.writeBytes(track("BBBBBBBBBBB"));
          tile.writeBytes(field(3, "https://yt3.googleusercontent.com/example-cover=s200".getBytes(StandardCharsets.UTF_8)));
          byte[] albumCover = field(7, tile.toByteArray());
          for (int i = 0; i < 4; i++) albumCover = field(8, albumCover);
          byte[] rewritten = CarBrowseData.localArtwork(albumCover, java.util.Map.of("BBBBBBBBBBB", "file:///covers/BBBBBBBBBBB.jpg"));
          if (!new String(rewritten, StandardCharsets.UTF_8).contains("file:///covers/BBBBBBBBBBB.jpg"))
            throw new AssertionError("single-track album thumbnail wasn't localized");
        }
      }`);
    execFileSync('javac', ['-d', dir, 'android/overlay/CarBrowseData.java', harness]);
    execFileSync('java', ['-cp', dir, 'app.morphe.extension.music.patches.jam.BrowseHarness']);
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
});
