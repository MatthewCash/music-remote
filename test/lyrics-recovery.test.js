import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

test('lyrics recovery allows six retries and ignores a retry after a track change', () => {
  const root = 'build/test/lyrics-recovery';
  mkdirSync(root, { recursive: true });
  const retry = execFileSync('python3', ['-c', `
from pathlib import Path
import runpy
patch = runpy.run_path('android/lyrics-recovery.py')
lyrics = Path('vendor/morphe-lyrics/extensions/music/src/main/java/app/morphe/extension/music/patches/lyrics')
for file, name in [('LyricsManager.java', 'patch_manager'),
                   ('requests/YouTubeMusicProvider.java', 'patch_ytmusic'),
                   ('storage/LyricsCache.java', 'patch_cache')]:
    apply = patch[name]
    patched = apply((lyrics / file).read_text())
    assert apply(patched) == patched
    if name == 'patch_manager':
        start = patched.index('    private static final long[] LYRIC_RETRY_DELAYS_MS')
        end = patched.index('    private void runProviderLookup(', start)
        print(patched[start:end].replace(
            'app.morphe.extension.music.patches.jam.RemoteLyricsSession.videoId(\\n                    VideoInformation.getVideoId())', 'playingVideoId'))
`], { encoding: 'utf8' });

  writeFileSync(`${root}/Harness.java`, `
import java.util.concurrent.atomic.AtomicInteger;

class Harness {
    private final AtomicInteger requestId = new AtomicInteger(1);
    private String preferenceVideoId = "first", playingVideoId = "first";
    private Object pendingTrack, unconfirmedVideoId;
    private static class Settings {
        static final java.util.concurrent.atomic.AtomicBoolean LYRICS_ENABLED =
            new java.util.concurrent.atomic.AtomicBoolean(true);
    }
    private record TrackInfo() {}
    private static class Utils {
        static Runnable pending;
        static long delay;
        static void runOnMainThreadDelayed(Runnable job, long millis) {
            if (pending != null) throw new AssertionError("Duplicate retry");
            pending = job;
            delay = millis;
        }
        static void runPending() {
            Runnable job = pending;
            pending = null;
            job.run();
        }
    }
    private int started;
    private void runProviderLookup(int id, TrackInfo track, int attempt) {
        if (attempt != ++started) throw new AssertionError("Incorrect attempt");
    }
    private void runOnLookupThread(Runnable job) { job.run(); }
${retry}
    public static void main(String[] args) {
        Harness manager = new Harness();
        TrackInfo track = new TrackInfo();
        long[] delays = {3000, 6000, 10000, 15000, 20000, 25000};
        for (int attempt = 0; attempt < delays.length; attempt++) {
            if (!manager.retryProviderLookup(1, track, attempt) || Utils.delay != delays[attempt]) {
                throw new AssertionError("Incorrect backoff");
            }
            Utils.runPending();
        }
        if (manager.started != 6 || manager.retryProviderLookup(1, track, 6)) {
            throw new AssertionError("Incorrect retry limit");
        }
        manager.retryProviderLookup(1, track, 0);
        manager.requestId.incrementAndGet();
        Utils.runPending();
        manager.retryProviderLookup(2, track, 0);
        manager.playingVideoId = "second";
        Utils.runPending();
        if (manager.started != 6) throw new AssertionError("Stale retry ran");
        System.out.println("PASS");
    }
}`);
  execFileSync('javac', ['-d', root, `${root}/Harness.java`]);
  assert.match(execFileSync('java', ['-cp', root, 'Harness'], { encoding: 'utf8' }), /PASS/);
});
