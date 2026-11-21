package app.morphe.extension.music.patches.jam;

import java.net.URI;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Rank all identifiable music entries in an account export, not just tablet plays. */
final class CarHistory {
    private static final long DAY = 86_400L;
    static final int TARGET = 2_000;
    static final int SCAN_TARGET = 2_400;
    static List<String> mixHome(Set<String> library, Set<String> home) {
        var main = library.iterator();
        var extras = home.iterator();
        List<String> result = new ArrayList<>(library.size() + home.size());
        while (main.hasNext() || extras.hasNext()) {
            for (int i = 0; i < 4 && main.hasNext(); i++) result.add(main.next());
            if (extras.hasNext()) result.add(extras.next());
        }
        return result;
    }
    static final long ROTATION_DAY_MS = DAY * 1_000;
    static boolean stale(long now, long saved, long played) {
        return now - Math.max(saved, played) >= 90 * ROTATION_DAY_MS;
    }

    static boolean canRotate(long now, long lastRotation, boolean enabled, boolean playing) {
        return enabled && !playing && now - lastRotation >= 7 * ROTATION_DAY_MS;
    }
    private static final int[] MIX = {0, 1, 0, 2, 0, 1, 0, 2, 0, 1};
    private final Map<String, Track> tracks = new HashMap<>();
    private final long now;

    CarHistory(long now) { this.now = now; }

    void add(String url, String header, String timestamp) {
        String id = musicId(url, header);
        if (id == null) return;
        long time;
        try { time = Instant.parse(timestamp).getEpochSecond(); }
        catch (RuntimeException invalid) { return; }
        Track track = tracks.computeIfAbsent(id, ignored -> new Track());
        track.latest = Math.max(track.latest, time);
        track.days.add(Math.floorDiv(time, DAY));
    }

    List<String> ranked() {
        Comparator<String> recent = Comparator.<String>comparingLong(id -> tracks.get(id).latest).reversed()
                .thenComparing(Comparator.naturalOrder());
        Comparator<String> favorites = Comparator.<String>comparingInt(id -> tracks.get(id).days.size())
                .reversed().thenComparing(recent);
        List<String> all = new ArrayList<>(tracks.keySet());
        List<List<String>> lanes = List.of(all.stream().sorted(favorites).toList(),
                all.stream().sorted(recent).toList(), all.stream()
                        .filter(id -> tracks.get(id).latest <= now - 90 * DAY).sorted(favorites).toList());
        Set<String> selected = new LinkedHashSet<>();
        int[] next = new int[lanes.size()];
        while (selected.size() < all.size()) {
            for (int lane : MIX) {
                List<String> choices = lanes.get(lane);
                while (next[lane] < choices.size() && !selected.add(choices.get(next[lane]++))) { }
            }
        }
        return new ArrayList<>(selected);
    }

    private static String musicId(String url, String header) {
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || !"/watch".equals(uri.getPath())) return null;
            String host = uri.getHost();
            boolean music = "music.youtube.com".equalsIgnoreCase(host);
            boolean youtube = "www.youtube.com".equalsIgnoreCase(host) || "youtube.com".equalsIgnoreCase(host);
            if (!music && !(youtube && "YouTube Music".equalsIgnoreCase(header))) return null;
            String query = uri.getRawQuery();
            if (query == null) return null;
            for (String item : query.split("&")) {
                if (item.matches("v=[A-Za-z0-9_-]{11}")) return item.substring(2);
            }
        } catch (IllegalArgumentException ignored) { }
        return null;
    }

    private static final class Track { long latest = Long.MIN_VALUE; final Set<Long> days = new HashSet<>(); }
}
