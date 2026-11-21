package app.morphe.extension.music.patches.jam;

import java.nio.charset.StandardCharsets;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;

/** Extract exact track IDs from nested native WatchEndpoint extensions, in wire order. */
final class CarBrowseData {
    private static final int WATCH = 48_687_757;
    private static final int MUSIC_WATCH = 57_703_777;

    static Set<String> tracks(byte[] data) {
        Set<String> ids = new LinkedHashSet<>();
        if (data != null && data.length <= 6_000_000) visit(data, 0, data.length, 0, ids, new int[]{250_000}, false);
        return ids;
    }

    static Set<String> suggestedSongs(byte[] data) {
        Set<String> ids = new LinkedHashSet<>();
        if (data != null && data.length <= 6_000_000) visit(data, 0, data.length, 0, ids, new int[]{250_000}, true);
        return ids;
    }

    /** Elements shelves carry their tile lists in an opaque length-delimited payload. */
    static byte[] filterElements(byte[] data, Set<String> saved) {
        return prune(data, saved, 0, new int[]{5000});
    }

    private static final java.util.regex.Pattern THUMBNAIL = java.util.regex.Pattern.compile(
            "(?:(?:https?:)?//)?(?:i[1-4]?\\.ytimg\\.com|img\\.youtube\\.com)/(?:vi|vi_webp)/([A-Za-z0-9_-]{11})/[^\\s]+"
    );
    private static final java.util.regex.Pattern MUSIC_IMAGE = java.util.regex.Pattern.compile(
            "(?:(?:https?:)?//)?(?:lh[3-6]\\.googleusercontent\\.com|(?:yt3|yt3music)\\.(?:googleusercontent|ggpht)\\.com)/[^\\s]+"
    );

    /** Keep the renderer and replace only thumbnail URLs whose video ID matches saved art. */
    static byte[] localArtwork(byte[] data, Map<String, String> artwork) {
        return artwork.isEmpty() ? data : rewriteArtwork(data, artwork, null, 0, new int[]{250_000});
    }

    private static byte[] rewriteArtwork(byte[] data, Map<String, String> artwork, String tile, int depth, int[] budget) {
        if (depth > 36 || data.length < 17 || budget[0] < 0) return data;
        ByteArrayOutputStream out = null;
        int[] at = {0};
        while (at[0] < data.length && --budget[0] >= 0) {
            int start = at[0];
            long tag = varint(data, at, data.length);
            if (tag <= 0 || tag > 0xffffffffL || (tag >>> 3) == 0) return data;
            byte[] replacement = null;
            switch ((int) tag & 7) {
                case 0: varint(data, at, data.length); break;
                case 1: at[0] += 8; break;
                case 5: at[0] += 4; break;
                case 2:
                    long len = varint(data, at, data.length);
                    if (len < 0 || len > data.length - at[0]) return data;
                    if (len >= 17) {
                        byte[] child = java.util.Arrays.copyOfRange(data, at[0], at[0] + (int) len);
                        if (child[0] == 'h' || child[0] == '/' || child[0] == 'i' || child[0] == 'l' || child[0] == 'y') {
                            String url = new String(child, StandardCharsets.UTF_8);
                            var match = THUMBNAIL.matcher(url);
                            String local = match.matches() ? artwork.get(match.group(1))
                                    : tile != null && MUSIC_IMAGE.matcher(url).matches() ? artwork.get(tile) : null;
                            if (local != null) replacement = local.getBytes(StandardCharsets.UTF_8);
                        }
                        if (replacement == null && containsThumbnailHost(child)) {
                            String context = tile;
                            if (depth >= 4 && containsMusicImage(child)) {
                                Set<String> ids = tracks(child);
                                if ((tag >>> 3) == 6) {
                                    String explicit = quickPickVideoId(child);
                                    if (explicit != null && artwork.containsKey(explicit)) ids = Set.of(explicit);
                                }
                                if (ids.size() == 1) context = ids.iterator().next();
                                else if (ids.size() > 1) {
                                    var known = ids.stream().filter(artwork::containsKey).limit(2).toList();
                                    if (known.size() == 1) context = known.get(0);
                                }
                            }
                            byte[] changed = rewriteArtwork(child, artwork, context, depth + 1, budget);
                            if (changed != child) replacement = changed;
                        }
                    }
                    at[0] += (int) len;
                    break;
                default: return data;
            }
            if (at[0] > data.length) return data;
            if (replacement != null) {
                if (out == null) { out = new ByteArrayOutputStream(data.length); out.write(data, 0, start); }
                writeField(out, (int) (tag >>> 3), replacement);
            } else if (out != null) out.write(data, start, at[0] - start);
        }
        if (out == null || at[0] != data.length) return data;
        return out.toByteArray();
    }

    private static boolean containsMusicImage(byte[] bytes) {
        String data = new String(bytes, StandardCharsets.ISO_8859_1);
        return data.contains(".googleusercontent.com/") || data.contains(".ggpht.com/");
    }

    private static boolean containsThumbnailHost(byte[] bytes) {
        String data = new String(bytes, StandardCharsets.ISO_8859_1);
        return data.contains(".ytimg.com/") || data.contains("img.youtube.com/")
                || data.contains(".googleusercontent.com/") || data.contains(".ggpht.com/");
    }

    // Quick picks keeps its primary video ID in a sibling of the cover, outside
    // the watch commands (which can also contain a whole radio queue).
    private static String quickPickVideoId(byte[] row) {
        int[] at = {0};
        while (at[0] < row.length) {
            long tag = varint(row, at, row.length);
            if (tag <= 0 || tag > 0xffffffffL) return null;
            switch ((int) tag & 7) {
                case 0: varint(row, at, row.length); break;
                case 1: at[0] += 8; break;
                case 5: at[0] += 4; break;
                case 2:
                    long len = varint(row, at, row.length);
                    if (len < 0 || len > row.length - at[0]) return null;
                    if ((tag >>> 3) == 17 && len == 13 && row[at[0]] == 10 && row[at[0] + 1] == 11) {
                        String id = new String(row, at[0] + 2, 11, StandardCharsets.US_ASCII);
                        return id.matches("[A-Za-z0-9_-]{11}") ? id : null;
                    }
                    at[0] += (int) len;
                    break;
                default: return null;
            }
        }
        return null;
    }

    private record Part(int field, int start, int end, byte[] child, Set<String> ids) {}

    private static byte[] prune(byte[] data, Set<String> saved, int depth, int[] budget) {
        if (depth > 32 || data.length > 1_000_000 || --budget[0] < 0) return data;
        List<Part> parts = new ArrayList<>();
        Set<String> all = tracks(data);
        if (java.util.Collections.disjoint(all, saved) || saved.containsAll(all)) return data;
        int[] at = {0};
        while (at[0] < data.length) {
            if (parts.size() >= 4096) return data;
            int start = at[0];
            long tag = varint(data, at, data.length);
            if (tag <= 0 || tag > 0xffffffffL || (tag >>> 3) == 0) return data;
            int field = (int)(tag >>> 3), payload = -1;
            byte[] child = null;
            Set<String> ids = Set.of();
            switch ((int)tag & 7) {
                case 0: varint(data, at, data.length); break;
                case 1: at[0] += 8; break;
                case 5: at[0] += 4; break;
                case 2:
                    long len = varint(data, at, data.length);
                    if (len < 0 || len > data.length - at[0]) return data;
                    payload = at[0];
                    at[0] += (int)len;
                    if (len >= 12 && field != WATCH) {
                        child = java.util.Arrays.copyOfRange(data, payload, at[0]);
                        ids = tracks(child);
                    }
                    break;
                default: return data;
            }
            if (at[0] > data.length) return data;
            parts.add(new Part(field, start, at[0], child, ids));
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream(data.length);
        boolean changed = false;
        for (Part part : parts) {
            if (!part.ids.isEmpty() && java.util.Collections.disjoint(part.ids, saved)) {
                // Mixed shelves also use distinct field numbers for tiles. Keep the
                // surrounding renderer and its no-track fields instead of dropping it.
                changed = true;
                continue;
            }
            if (part.child != null && !part.ids.isEmpty() && !saved.containsAll(part.ids)) {
                byte[] filtered = prune(part.child, saved, depth + 1, budget);
                if (filtered != part.child) {
                    writeVarint(out, ((long)part.field << 3) | 2);
                    writeVarint(out, filtered.length);
                    out.write(filtered, 0, filtered.length);
                    changed = true;
                    continue;
                }
            }
            out.write(data, part.start, part.end - part.start);
        }
        return changed ? out.toByteArray() : data;
    }

    private static void writeVarint(ByteArrayOutputStream out, long n) {
        while (n >= 128) { out.write((int)n | 128); n >>>= 7; }
        out.write((int)n);
    }

    static void writeField(ByteArrayOutputStream out, int field, byte[] data) {
        writeVarint(out, ((long) field << 3) | 2);
        writeVarint(out, data.length);
        out.write(data, 0, data.length);
    }

    private static void visit(byte[] data, int start, int end, int depth, Set<String> ids, int[] budget, boolean musicOnly) {
        if (depth > 36 || ids.size() >= (musicOnly ? 120 : 4000)) return;
        int[] at = {start};
        while (at[0] < end && --budget[0] >= 0) {
            long tag = varint(data, at, end);
            if (tag <= 0 || tag > 0xffffffffL || (tag >>> 3) == 0) return;
            switch ((int) tag & 7) {
                case 0: if (varint(data, at, end) == -1 && at[0] >= end) return; break;
                case 1: at[0] += 8; break;
                case 5: at[0] += 4; break;
                case 2:
                    long len = varint(data, at, end);
                    if (len < 0 || len > end - at[0]) return;
                    int stop = at[0] + (int)len;
                    int number = (int)(tag >>> 3);
                    if (number == WATCH || (musicOnly && number == MUSIC_WATCH)) {
                        String id = endpointId(data, at[0], stop);
                        if (id != null && (!musicOnly || isSong(data, at[0], stop, number))) ids.add(id);
                    } else if (len >= 17) visit(data, at[0], stop, depth + 1, ids, budget, musicOnly);
                    at[0] = stop;
                    if (musicOnly && ids.size() >= 120) return;
                    break;
                default: return;
            }
        }
    }

    private static String endpointId(byte[] data, int start, int end) {
        int[] at = {start};
        while (at[0] < end) {
            long tag = varint(data, at, end);
            if (tag <= 0 || tag > 0xffffffffL) return null;
            switch ((int) tag & 7) {
                case 0: varint(data, at, end); break;
                case 1: at[0] += 8; break;
                case 5: at[0] += 4; break;
                case 2:
                    long length = varint(data, at, end);
                    if (length < 0 || length > end - at[0]) return null;
                    if (tag == 10 && length == 11) {
                        String id = new String(data, at[0], 11, StandardCharsets.US_ASCII);
                        return id.matches("[A-Za-z0-9_-]{11}") ? id : null;
                    }
                    at[0] += (int) length;
                    break;
                default: return null;
            }
        }
        return null;
    }

    private static boolean isSong(byte[] data, int start, int end, int endpoint) {
        // Same two music-type sources used by YTM's native command classifier.
        long type = endpoint == WATCH ? fieldValue(data, start, end, 136656028, 136657325, 2)
                : fieldValue(data, start, end, 10, 6);
        return type == 1 || type == 2 || type == 5;
    }

    private static long fieldValue(byte[] data, int start, int end, int field, int... nested) {
        int[] at = {start};
        while (at[0] < end) {
            long tag = varint(data, at, end);
            if (tag <= 0 || tag > 0xffffffffL) break;
            int number = (int)(tag >>> 3);
            switch ((int) tag & 7) {
                case 0:
                    long value = varint(data, at, end);
                    if (number == field && nested.length == 0) return value;
                    break;
                case 1: at[0] += 8; break;
                case 5: at[0] += 4; break;
                case 2:
                    long length = varint(data, at, end);
                    if (length < 0 || length > end - at[0]) return -1;
                    int stop = at[0] + (int) length;
                    if (number == field && nested.length > 0) return fieldValue(data, at[0], stop, nested[0],
                            java.util.Arrays.copyOfRange(nested, 1, nested.length));
                    at[0] = stop;
                    break;
                default: return -1;
            }
        }
        return -1;
    }

    private static long varint(byte[] data, int[] at, int end) {
        long value = 0;
        for (int shift = 0; shift < 64 && at[0] < end; shift += 7) {
            int b = data[at[0]++] & 255;
            value |= (long)(b & 127) << shift;
            if ((b & 128) == 0) return value;
        }
        return -1;
    }
}
