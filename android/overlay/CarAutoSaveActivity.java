package app.morphe.extension.music.patches.jam;

import android.app.Activity;
import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.Looper;
import android.util.AtomicFile;
import android.util.JsonReader;
import android.util.JsonToken;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import app.morphe.extension.music.patches.downloads.LocalDownloadManager;
import app.morphe.extension.music.patches.downloads.OfflinePlaybackService;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/** Private, opt-in queue fed by the owner's YouTube Music watch-history export. */
public final class CarAutoSaveActivity extends Activity {
    private static final int PICK = 7136, PERIODIC = 7137, ASAP = 7138;
    private static final long CAP = 25_000_000_000L, RESERVE = 15_000_000_000L;
    private static final long DAY = CarHistory.ROTATION_DAY_MS;
    private static final long HISTORY_INTERVAL = 30 * 60_000L, HISTORY_RETRY = 5 * 60_000L;
    private static final ExecutorService worker = Executors.newSingleThreadExecutor();
    private static final int PARALLEL_DOWNLOADS = 3;
    private static final ExecutorService transfers = Executors.newFixedThreadPool(PARALLEL_DOWNLOADS);
    private static final ExecutorService snapshots = Executors.newSingleThreadExecutor();
    private static final AtomicBoolean busy = new AtomicBoolean();
    private static final Map<String, Transfer> inFlight = new ConcurrentHashMap<>();

    private static final class Transfer {
        volatile String title;
        volatile long progress, expected;
        Transfer(String id) { title = id; }
    }
    private final Handler ui = new Handler(Looper.getMainLooper());
    private TextView status;
    private Button toggle;
    private boolean refreshing;

    public static boolean available(Context context) {
        return new Intent(context, CarAutoSaveActivity.class).resolveActivity(context.getPackageManager()) != null;
    }

    public static void open(Context context) {
        if (available(context)) context.startActivity(new Intent(context, CarAutoSaveActivity.class));
    }

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle("Auto-save status");
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad, pad, pad);
        status = new TextView(this);
        status.setTextSize(18);
        page.addView(status);
        Button importButton = new Button(this);
        importButton.setText("Import account watch history (JSON)");
        importButton.setOnClickListener(v -> startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .setType("*/*").addCategory(Intent.CATEGORY_OPENABLE), PICK));
        page.addView(importButton);
        toggle = new Button(this);
        toggle.setOnClickListener(v -> {
            boolean enable = !enabled(this);
            prefs(this).edit().putBoolean("enabled", enable).putBoolean("configured", true).apply();
            if (enable) schedule(this);
            else {
                JobScheduler scheduler = getSystemService(JobScheduler.class);
                scheduler.cancel(ASAP);
                scheduler.cancel(PERIODIC);
            }
            refreshStatus();
        });
        page.addView(toggle);
        Button scanButton = new Button(this);
        scanButton.setText("Scan older YouTube Music history");
        scanButton.setOnClickListener(v -> {
            CarAccountHistory.armScan(false);
            Toast.makeText(this, "Open YouTube Music History and leave it visible to scan older pages.",
                    Toast.LENGTH_LONG).show();
        });
        page.addView(scanButton);
        Button playlists = new Button(this);
        playlists.setText("Scan Liked Music or a saved playlist");
        playlists.setOnClickListener(v -> {
            CarAccountHistory.armScan(true);
            Toast.makeText(this, "Open one playlist from Library and leave it visible to scan.", Toast.LENGTH_LONG).show();
        });
        page.addView(playlists);
        android.widget.CheckBox rotate = new android.widget.CheckBox(this);
        rotate.setText("Rotate stale playlist downloads (90 days)");
        rotate.setChecked(prefs(this).getBoolean("rotate", false));
        rotate.setOnCheckedChangeListener((view, checked) -> {
            prefs(this).edit().putBoolean("rotate", checked).apply();
            if (checked && enabled(this)) schedule(this);
            refreshStatus();
        });
        page.addView(rotate);
        setContentView(page);
    }

    private final Runnable ticker = new Runnable() {
        @Override public void run() { refreshStatus(); ui.postDelayed(this, 1500); }
    };

    @Override protected void onStart() {
        super.onStart();
        if (enabled(this) && !busy.get()) schedule(this);
        ticker.run();
    }
    @Override protected void onStop() { ui.removeCallbacks(ticker); super.onStop(); }

    private void refreshStatus() {
        toggle.setText(enabled(this) ? "Pause auto-save" : "Enable auto-save (any network)");
        if (refreshing) return;
        refreshing = true;
        Context context = getApplicationContext();
        snapshots.execute(() -> {
            String text;
            try {
                Map<String, Long> saved = catalog(context);
                String account = CarAccountHistory.accountKey();
                Set<String> preferred = preferred(context, account);
                List<String> candidates = ranked(context, account, preferred);
                long left = candidates.stream().filter(id -> !saved.containsKey(id)).count();
                Set<String> home = sourceIds(context, "home_", account);
                long unsavedHome = home.stream().filter(id -> !saved.containsKey(id)).count();
                long now = System.currentTimeMillis();
                long historyChecked = prefs(context).getLong("history_checked_" + account, 0);
                boolean ready = candidates.stream().anyMatch(id -> !saved.containsKey(id)
                        && prefs(context).getLong("retry_" + id, 0) <= now);
                long filling = Math.min(left, Math.max(0, CarHistory.TARGET - saved.size()));
                long used = saved.values().stream().mapToLong(Long::longValue).sum();
                List<Transfer> active = new ArrayList<>(inFlight.values());
                long total = active.stream().mapToLong(t -> t.expected).sum();
                long progress = active.stream().mapToLong(t -> t.progress).sum();
                String state = !enabled(context) ? "Paused"
                         : !active.isEmpty() ? "Saving " + (active.size() == 1 ? active.get(0).title : active.size() + " tracks in parallel")
                                 + (total > 0 ? " · " + Math.min(100, 100 * progress / total) + "%" : "")
                         : saved.size() >= CarHistory.TARGET ? "Offline goal reached"
                         : left == 0 ? "Open Home online or scan History, Liked Music, or a playlist to add songs"
                         : full(context, used) ? "Storage limit reached"
                         : !hasValidatedNetwork(context) ? "Waiting for an internet connection"
                         : !ready ? "Waiting to retry tracks that could not be downloaded"
                         : "Waiting for Android to start the next download batch";
                String estimate = saved.isEmpty() || filling == 0 ? "" : " · ~" + size(filling * (used / saved.size()));
                text = state + "\n\n" + saved.size() + " ready offline · goal: " + CarHistory.TARGET
                        + " tracks · " + size(used) + " of " + size(CAP)
                         + "\n" + filling + " queued toward goal" + estimate + " · " + left + " unsaved candidates"
                         + "\nHome suggestions: " + home.size() + " found · " + unsavedHome + " not saved"
                         + "\nRecent History: " + (historyChecked == 0 ? "not synced yet"
                                 : "last synced " + android.text.format.DateUtils.getRelativeTimeSpanString(historyChecked));
            } catch (Exception error) { text = "Could not read the offline catalogue"; }
            final String result = text;
            ui.post(() -> { status.setText(result); refreshing = false; });
        });
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK || result != RESULT_OK || data == null || data.getData() == null) return;
        Context context = getApplicationContext();
        snapshots.execute(() -> {
            try (JsonReader reader = new JsonReader(new InputStreamReader(
                    context.getContentResolver().openInputStream(data.getData()), StandardCharsets.UTF_8))) {
                CarHistory history = new CarHistory(System.currentTimeMillis() / 1000);
                reader.beginArray();
                while (reader.hasNext()) {
                    String url = "", header = "", time = "";
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) { reader.skipValue(); continue; }
                    reader.beginObject();
                    while (reader.hasNext()) {
                        String key = reader.nextName();
                        if (reader.peek() != JsonToken.STRING) { reader.skipValue(); continue; }
                        switch (key) {
                            case "titleUrl": url = reader.nextString(); break;
                            case "header": header = reader.nextString(); break;
                            case "time": time = reader.nextString(); break;
                            default: reader.skipValue();
                        }
                    }
                    reader.endObject();
                    history.add(url, header, time);
                }
                reader.endArray();
                if (reader.peek() != JsonToken.END_DOCUMENT) throw new IOException("Unexpected data after history array");
                List<String> ids = history.ranked();
                if (ids.isEmpty()) throw new IOException("No identifiable music tracks");
                AtomicFile file = queue(context);
                FileOutputStream out = file.startWrite();
                try {
                    for (String id : ids) out.write((id + "\n").getBytes(StandardCharsets.US_ASCII));
                    file.finishWrite(out);
                } catch (IOException failure) { file.failWrite(out); throw failure; }
                if (enabled(context)) schedule(context);
                ui.post(() -> Toast.makeText(context, "Imported " + ids.size() + " music tracks", Toast.LENGTH_SHORT).show());
            } catch (Exception error) {
                ui.post(() -> Toast.makeText(context, "Couldn't import music history. Choose the Takeout watch-history JSON file.", Toast.LENGTH_LONG).show());
            }
        });
    }

    private static SharedPreferences prefs(Context c) { return c.getSharedPreferences("car_auto_save", MODE_PRIVATE); }
    private static boolean enabled(Context c) { return prefs(c).getBoolean("enabled", false); }
    static boolean configured(Context c) { return prefs(c).getBoolean("configured", enabled(c)); }
    static File directory(Context c) {
        File music = c.getExternalFilesDir(Environment.DIRECTORY_MUSIC);
        return music == null ? null : new File(music, "Morphe");
    }
    private static AtomicFile queue(Context c) { return new AtomicFile(new File(c.getFilesDir(), "car-watch-history")); }

    static int candidateCount(Context c, String account) throws IOException {
        return ranked(c, account, preferred(c, account)).size();
    }

    private static Set<String> preferred(Context c, String account) throws IOException {
        Set<String> imported = new LinkedHashSet<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(queue(c).openRead(), StandardCharsets.US_ASCII))) {
            String id;
            while ((id = reader.readLine()) != null) if (id.matches("[A-Za-z0-9_-]{11}")) imported.add(id);
        } catch (java.io.FileNotFoundException missing) { /* No import yet. */ }
        Set<String> ids = new LinkedHashSet<>();
        var history = imported.iterator();
        for (String id : prefs(c).getString("native_" + account, "").split("\n")) {
            if (!id.matches("[A-Za-z0-9_-]{11}") || imported.contains(id)) continue;
            for (int i = 0; i < 4 && history.hasNext(); i++) ids.add(history.next());
            ids.add(id);
        }
        history.forEachRemaining(ids::add);
        for (String id : prefs(c).getString("liked_" + account, "").split("\n")) {
            if (id.matches("[A-Za-z0-9_-]{11}")) ids.add(id);
        }
        return ids;
    }

    private static List<String> ranked(Context c, String account, Set<String> preferred) {
        Set<String> ids = new LinkedHashSet<>(preferred);
        ids.addAll(sourceIds(c, "playlist_", account));
        long now = System.currentTimeMillis();
        Set<String> suggested = sourceIds(c, "home_", account);
        suggested.removeAll(ids);
        var result = CarHistory.mixHome(ids, suggested);
        result.removeIf(id -> prefs(c).getLong("retired_" + account + "_" + id, 0) > now);
        return result;
    }

    private static Set<String> sourceIds(Context c, String source, String account) {
        Set<String> ids = new LinkedHashSet<>();
        for (String id : prefs(c).getString(source + account, "").split("\n")) {
            if (id.matches("[A-Za-z0-9_-]{11}")) ids.add(id);
        }
        return ids;
    }

    static void learnHome(Context c, String account, Set<String> page) {
        if (!enabled(c) || !account.equals(CarAccountHistory.accountKey())) return;
        android.util.Log.i("CarNativeHome", "Live Home: " + page.size() + " classified song suggestions");
        if (page.isEmpty()) return;
        String key = "home_" + account;
        String latest = String.join("\n", page);
        SharedPreferences p = prefs(c);
        if (latest.equals(p.getString(key, ""))) return;
        p.edit().putString(key, latest).apply();
        schedule(c);
    }

    static synchronized void learnTracks(Context c, String account, Set<String> page, String source) {
        SharedPreferences p = prefs(c);
        String key = source + account;
        Set<String> all = new LinkedHashSet<>();
        for (String id : p.getString(key, "").split("\n")) if (!id.isEmpty()) all.add(id);
        if (!all.addAll(page)) return;
        p.edit().putString(key, String.join("\n", all)).apply();
        if (enabled(c)) schedule(c);
    }

    static boolean beginHistorySync(Context c, String account) {
        if (!enabled(c) || !hasValidatedNetwork(c)) return false;
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        String attempt = "history_attempt_" + account;
        if (recent(now, p.getLong("history_checked_" + account, 0), HISTORY_INTERVAL)
                || recent(now, p.getLong(attempt, 0), HISTORY_RETRY)) return false;
        p.edit().putLong(attempt, now).apply();
        return true;
    }

    private static boolean recent(long now, long then, long interval) {
        return then > 0 && then <= now && now - then < interval;
    }

    static synchronized void recordHistorySync(Context c, String account, Set<String> page) {
        if (!enabled(c) || !account.equals(CarAccountHistory.accountKey())) return;
        SharedPreferences.Editor edit = prefs(c).edit().putLong("history_checked_" + account, System.currentTimeMillis());
        if (!page.isEmpty()) {
            Set<String> all = new LinkedHashSet<>(page);
            all.addAll(sourceIds(c, "native_", account));
            edit.putString("native_" + account, String.join("\n", all));
        }
        // The current job reads this queue immediately after syncing.
        edit.apply();
    }

    public static void onMusicResume(Context c) {
        if (enabled(c)) schedule(c);
    }

    private static Map<String, Long> catalog(Context c) {
        Map<String, Long> files = new HashMap<>();
        File root = directory(c);
        File[] children = root == null ? null : root.listFiles();
        if (children != null) for (File file : children) {
            String name = file.getName();
            if (!file.isFile() || file.length() == 0 || !(name.endsWith(".webm") || name.endsWith(".m4a"))) continue;
            files.merge(name.substring(0, name.lastIndexOf('.')), file.length(), Long::sum);
        }
        return files;
    }

    private static File audio(Context c, String id) {
        File root = directory(c);
        if (root == null) return null;
        File webm = new File(root, id + ".webm"), m4a = new File(root, id + ".m4a");
        if (webm.isFile() == m4a.isFile()) return null;
        return webm.isFile() ? webm : m4a;
    }

    private static String owned(String account, String id) { return "owned_" + account + "_" + id; }
    private static String played(String account, String id) { return "played_" + account + "_" + id; }
    private static String signature(File file) { return file.getName() + ":" + file.length() + ":" + file.lastModified(); }

    public static void noteOfflinePlay(Context c, String id) {
        String account = CarAccountHistory.accountKey();
        SharedPreferences p = prefs(c);
        if (!p.contains(owned(account, id))) return;
        long now = System.currentTimeMillis();
        if (now - p.getLong(played(account, id), 0) > 60_000) p.edit().putLong(played(account, id), now).apply();
    }

    private static File rotationVictim(Context c, String account, Set<String> saved, Set<String> preferred) {
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        if (!CarHistory.canRotate(now, p.getLong("rotation_" + account, 0), p.getBoolean("rotate", false),
                OfflinePlaybackService.carPlaybackActive())) return null;
        File oldest = null;
        long last = now;
        Set<String> playlists = sourceIds(c, "playlist_", account);
        for (String id : saved) {
            if (!playlists.contains(id) || preferred.contains(id) || CarNativeHome.inOfflineQueue(id)) continue;
            String fingerprint = p.getString(owned(account, id), "");
            if (fingerprint.isEmpty()) continue;
            File file = audio(c, id);
            if (file == null || !fingerprint.equals(signature(file))) continue;
            long lastPlay = p.getLong(played(account, id), 0);
            long used = Math.max(file.lastModified(), lastPlay);
            if (CarHistory.stale(now, file.lastModified(), lastPlay) && (used < last || (used == last && oldest != null
                    && file.getName().compareTo(oldest.getName()) < 0))) {
                oldest = file;
                last = used;
            }
        }
        return oldest;
    }

    private static boolean retire(Context c, String account, File victim) throws IOException {
        if (!CarAccountHistory.accountKey().equals(account) || !enabled(c)) return false;
        String name = victim.getName();
        String id = name.substring(0, name.lastIndexOf('.'));
        if (!victim.equals(rotationVictim(c, account, Set.of(id), preferred(c, account)))) return false;
        SharedPreferences p = prefs(c);
        long now = System.currentTimeMillis();
        // Keep sidecars; only the verified audio file is owned by this rotation.
        if (!victim.delete()) return false;
        p.edit().remove(owned(account, id)).remove(played(account, id))
                .putLong("retired_" + account + "_" + id, now + 180 * DAY)
                .putLong("rotation_" + account, now).apply();
        return true;
    }

    private static boolean full(Context c, long used) { return !room(c, used, 1); }
    private static boolean room(Context c, long used, long bytes) {
        File root = directory(c);
        return root != null && bytes <= CAP - used && bytes <= root.getParentFile().getUsableSpace() - RESERVE;
    }
    private static String size(long bytes) {
        return String.format(Locale.US, bytes >= 1e9 ? "%.1f GB" : "%.1f MB", bytes / (bytes >= 1e9 ? 1e9 : 1e6));
    }

    private static void schedule(Context c) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        ComponentName service = new ComponentName(c, DownloadJob.class);
        if (scheduler.getPendingJob(PERIODIC) == null) scheduler.schedule(new JobInfo.Builder(PERIODIC, service)
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY).setPeriodic(15 * 60_000L).setPersisted(true).build());
        scheduleBatch(c, 0);
    }

    private static boolean hasValidatedNetwork(Context context) {
        var manager = context.getSystemService(android.net.ConnectivityManager.class);
        var caps = manager == null ? null : manager.getNetworkCapabilities(manager.getActiveNetwork());
        return caps != null && caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED);
    }

    private static void scheduleBatch(Context c, long delayMs) {
        JobScheduler scheduler = c.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(ASAP) != null) return;
        var job = new JobInfo.Builder(ASAP, new ComponentName(c, DownloadJob.class))
                .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY);
        if (delayMs > 0) job.setMinimumLatency(delayMs);
        scheduler.schedule(job.build());
    }

    public static final class DownloadJob extends JobService {
        private final Map<JobParameters, AtomicBoolean> running = new HashMap<>();

        @Override public boolean onStartJob(JobParameters parameters) {
            if (!enabled(this) || !busy.compareAndSet(false, true)) return false;
            AtomicBoolean active = new AtomicBoolean(true);
            running.put(parameters, active);
            worker.execute(() -> {
                boolean retry = false;
                try {
                    CarAccountHistory.syncRecent(this, () -> active.get() && enabled(this));
                    if (active.get()) retry = runBatch(active);
                }
                catch (IOException | RuntimeException ignored) { retry = true; }
                finally {
                    busy.set(false);
                    final boolean reschedule = retry;
                    new Handler(Looper.getMainLooper()).post(() -> {
                        if (running.remove(parameters) == null) return;
                        // A periodic job otherwise waits for its next window. Use a
                        // one-shot follow-up; Android still applies network and quota rules.
                        boolean followUp = reschedule && enabled(this);
                        boolean periodic = parameters.getJobId() == PERIODIC;
                        jobFinished(parameters, followUp && !periodic);
                        if (periodic && followUp) scheduleBatch(this, 30_000);
                    });
                }
            });
            return true;
        }

        private boolean runBatch(AtomicBoolean active) throws IOException {
            int failed = 0;
            app.morphe.extension.music.patches.jam.CarTrackArtwork.normalizeAll(directory(this));
            Map<String, Long> saved = catalog(this);
            long used = saved.values().stream().mapToLong(Long::longValue).sum();
            String account = CarAccountHistory.accountKey();
            repairSavedMetadata(saved.keySet(), account, active);
            Set<String> preferred = preferred(this, account);
            Set<String> playlists = sourceIds(this, "playlist_", account);
            var candidates = ranked(this, account, preferred).iterator();
            while (candidates.hasNext()) {
                if (!enabled(this) || !active.get() || !account.equals(CarAccountHistory.accountKey()) || full(this, used)) return false;
                int remaining = CarHistory.TARGET - saved.size();
                File victim = remaining > 0 ? null : rotationVictim(this, account, saved.keySet(), preferred);
                if (remaining <= 0 && victim == null) return false;
                int width = victim == null ? Math.min(remaining, PARALLEL_DOWNLOADS) : 1;
                long before = used;
                CarDownloadBudget budget = new CarDownloadBudget(bytes -> room(this, before, bytes));
                Map<String, CompletableFuture<Long>> wave = new java.util.LinkedHashMap<>();
                while (wave.size() < width && candidates.hasNext()) {
                    String id = candidates.next();
                    if (saved.containsKey(id) || prefs(this).getLong("retry_" + id, 0) > System.currentTimeMillis()) continue;
                    if (victim != null && !preferred.contains(id) && !playlists.contains(id)) continue;
                    wave.put(id, CompletableFuture.supplyAsync(() -> transfer(id, account, active, budget), transfers));
                }
                // Drain the whole wave before making a rotation or releasing the job lock.
                boolean retry = false;
                for (var entry : wave.entrySet()) {
                    String id = entry.getKey();
                    long bytes = entry.getValue().join();
                    if (bytes > 0) {
                        used += bytes;
                        saved.put(id, bytes);
                        failed = 0;
                        File fresh = audio(this, id);
                        boolean complete = fresh != null && fresh.length() == bytes
                                && new File(fresh.getParentFile(), id + ".json").length() > 0;
                        if (complete && !preferred.contains(id) && playlists.contains(id)) {
                            prefs(this).edit().putString(owned(account, id), signature(fresh)).apply();
                        }
                        if (victim != null) {
                            if (complete && active.get()) retire(this, account, victim);
                            return false;
                        }
                    } else if (bytes < 0 && active.get() && enabled(this)) {
                        prefs(this).edit().putLong("retry_" + id, System.currentTimeMillis() + 30 * 60_000L).apply();
                        if (++failed >= 3) retry = true;
                    }
                }
                if (retry || budget.denied()) return true;
            }
            return false;
        }

        private void repairSavedMetadata(Set<String> ids, String account, AtomicBoolean active) {
            int limit = 12;
            for (String id : ids) {
                if (limit <= 0 || !active.get() || !enabled(this) || !account.equals(CarAccountHistory.accountKey())) return;
                File file = audio(this, id);
                if (file == null) continue;
                File directory = file.getParentFile();
                if (new File(directory, id + ".json").length() > 0 && new File(directory, id + ".jpg").length() > 0) continue;
                String key = "repair_" + id;
                if (prefs(this).getLong(key, 0) > System.currentTimeMillis()) continue;
                limit--;
                if (LocalDownloadManager.carRepairMetadata(file,
                        () -> active.get() && enabled(this) && account.equals(CarAccountHistory.accountKey()))) {
                    android.util.Log.i("CarNativeHome", "Repaired saved metadata: " + id);
                } else if (active.get()) {
                    prefs(this).edit().putLong(key, System.currentTimeMillis() + 30 * 60_000L).apply();
                }
            }
        }

        private long transfer(String id, String account, AtomicBoolean active, CarDownloadBudget budget) {
            Transfer state = new Transfer(id);
            inFlight.put(id, state);
            long bytes = 0;
            try {
                bytes = LocalDownloadManager.carAutoSave(id,
                        length -> active.get() && enabled(this) && account.equals(CarAccountHistory.accountKey())
                                && budget.allow(id, length),
                        (downloaded, total) -> { state.progress = Math.max(state.progress, downloaded); state.expected = total; },
                        title -> state.title = title);
                return bytes < 0 && budget.denied(id) ? 0 : bytes;
            } catch (RuntimeException failure) {
                return -1;
            } finally {
                budget.finish(id, bytes);
                inFlight.remove(id);
            }
        }

        @Override public boolean onStopJob(JobParameters parameters) {
            AtomicBoolean active = running.remove(parameters);
            if (active != null) active.set(false);
            return enabled(this);
        }
    }
}
