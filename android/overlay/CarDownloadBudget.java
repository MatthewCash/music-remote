package app.morphe.extension.music.patches.jam;

import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.LongPredicate;

/** Share the remaining storage allowance across one wave, including completed transfers. */
final class CarDownloadBudget {
    private final LongPredicate fits;
    private final Map<String, Long> reserved = new HashMap<>();
    private final Set<String> denied = new HashSet<>();
    private long allocated;

    CarDownloadBudget(LongPredicate fits) { this.fits = fits; }

    synchronized boolean allow(String id, long bytes) {
        if (bytes <= 1) return fits.test(1);
        long previous = reserved.getOrDefault(id, 0L);
        if (previous >= bytes) return true;
        long increase = bytes - previous;
        if (increase > Long.MAX_VALUE - allocated || !fits.test(allocated + increase)) {
            denied.add(id);
            return false;
        }
        allocated += increase;
        reserved.put(id, bytes);
        return true;
    }

    synchronized void finish(String id, long bytes) {
        Long previous = reserved.remove(id);
        if (previous != null) allocated -= previous;
        if (bytes > 0) allocated += bytes;
    }

    synchronized boolean denied(String id) { return denied.contains(id); }
    synchronized boolean denied() { return !denied.isEmpty(); }
}
