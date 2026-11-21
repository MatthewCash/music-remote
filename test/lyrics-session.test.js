import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

test('custom lyrics integration is optional, idempotent, and isolates remote identity from local playback', () => {
  const root = 'build/test/lyrics-session';
  const lyrics = `${root}/extensions/music/src/main/java/app/morphe/extension/music/patches/lyrics`;
  mkdirSync(`${lyrics}/ui`, { recursive: true });
  mkdirSync(`${lyrics}/requests`, { recursive: true });
  writeFileSync(`${lyrics}/LyricsManager.java`, `class LyricsManager {
    public void onSetMetadata(@Nullable MediaMetadata metadata) {
    }
    public void onSetPlaybackState(@Nullable PlaybackState playbackState) {
    }
    public void onDisplayedTrackChanged(@Nullable String title, @Nullable String artist, @Nullable Uri mediaUri) {
    }
    public void reloadCurrentTrack() {
        String id = VideoInformation.getVideoId();
        long position = VideoInformation.getVideoTime();
    }
    private long computeExpectedPositionMs() {
        return 0;
    }
}`);
  writeFileSync(`${lyrics}/requests/YouTubeMusicProvider.java`, 'String id = VideoInformation.getVideoId();');
   writeFileSync(`${lyrics}/ui/LyricsPanelView.java`, `class LyricsPanelView {
    private boolean seekPending;
    private static final long MANUAL_SCROLL_PAUSE_MILLISECONDS = 5000;

    void build() {
        buttonRow.setLayoutTransition(buttonTransition);
                    if (state != LyricsManager.State.ERROR && showTranscribePrompt()) {
            long duration = VideoInformation.getVideoLength();
            VideoInformation.seekTo(seekTime);
                        startRowHeightAnimation(resizes, true, revealTask);
                    }
                });
    }

    void layout() {
        if (x) {
        }
    }

    private int restoreAnchorIndex(int preserveIndex) {
        return preserveIndex;
    }

    void anchor() {
        if (lyrics == null
                || seekPending) {
            return;
        }
    }

    void tap() {
                    userScrollUntilUptimeMs = 0;
                    seekPending = true;
    }

    private void scrollAnchorIntoView(int anchor, boolean lineChanged) {
        if (seekPending) {
            return;
        }
    }
}`);
  writeFileSync(`${lyrics}/ui/LyricsPanelInstaller.java`, '    private static boolean install() {');
  const apply = () => execFileSync('python3', ['android/lyrics-session.py', root]);
  apply();
  const manager = readFileSync(`${lyrics}/LyricsManager.java`, 'utf8');
  assert.match(manager, /remoteUpdate\(String video/);
  assert.match(manager, /RemoteLyricsSession.videoId\(VideoInformation.getVideoId\(\)\)/);
  assert.match(manager, /RemoteLyricsSession.position\(VideoInformation.getVideoTime\(\)\)/);
  assert.match(manager, /remoteLocalMetadata = metadata;\s+if .*DesktopRemote.active\(\)\) return;/);
  assert.doesNotMatch(manager, /VideoInformation.setVideo/);
  assert.match(manager, /computeExpectedPositionMs\(\) \{\s+if .*DesktopRemote.active\(\)\) return .*RemoteLyricsSession.position\(0\);/);
  assert.match(readFileSync(`${lyrics}/requests/YouTubeMusicProvider.java`, 'utf8'), /RemoteLyricsSession.videoId/);
  assert.match(readFileSync(`${lyrics}/ui/LyricsPanelView.java`, 'utf8'), /Native fallback can still belong to the paused local song/);
   assert.match(readFileSync(`${lyrics}/ui/LyricsPanelView.java`, 'utf8'), /buttonRow.setLayoutTransition\(null\)/);
  assert.match(readFileSync(`${lyrics}/ui/LyricsPanelInstaller.java`, 'utf8'), /existing != null && existing.getParent\(\) == panel\) return;/);
   const panel = readFileSync(`${lyrics}/ui/LyricsPanelView.java`, 'utf8');
   assert.match(panel, /forceLyricsLayout\(linesContainer\);\s+scrollView.forceLayout\(\);\s+requestLayout\(\);/);
   assert.match(panel, /startRowHeightAnimation\(resizes, true, revealTask\);\s+}\s+requestLyricsLayout\(\);/);
   assert.match(panel, /if \(lyricsLayoutPending\) return;/);
   assert.match(panel, /SEEK_CONFIRM_TIMEOUT_MILLISECONDS = 2000/);
   assert.match(panel, /private long seekPendingUntilUptimeMs;/);
   assert.match(panel, /seekPendingUntilUptimeMs = SystemClock.uptimeMillis\(\)\s+\+ SEEK_CONFIRM_TIMEOUT_MILLISECONDS;/);
   assert.match(panel, /private boolean seekStillPending\(\)/);
   assert.match(panel, /if \(seekStillPending\(\)\) \{\s+return;\s+\}/);
   assert.match(panel, /\|\| seekStillPending\(\)\) \{/);
  assert.match(panel, /RemoteLyricsSession.duration\(VideoInformation.getVideoLength\(\)\)/);
  assert.match(panel, /RemoteLyricsSession.seekTo\(seekTime\)/);
  assert.doesNotMatch(panel, /VideoInformation.seekTo/);
  apply();
  assert.equal(readFileSync(`${lyrics}/LyricsManager.java`, 'utf8'), manager);
  assert.equal(readFileSync(`${lyrics}/ui/LyricsPanelView.java`, 'utf8'), panel);
  execFileSync('python3', ['android/lyrics-session.py', `${root}/no-custom-lyrics`]);
});

test('lyric taps seek remotely without touching local playback and use remote duration', () => {
  const root = 'build/test/lyrics-seek';
  const pkg = 'app/morphe/extension/music/patches/jam';
  const stubs = {
    'android/util/Log.java': 'package android.util; public class Log { public static int d(String t,String m){return 0;} public static int w(String t,String m,Throwable e){return 0;} }',
    'org/json/JSONObject.java': 'package org.json; public class JSONObject { public JSONObject optJSONObject(String k){return null;} public JSONArray optJSONArray(String k){return null;} public String optString(String k){return "";} public long optLong(String k){return 0;} public boolean optBoolean(String k){return false;} }',
    'org/json/JSONArray.java': 'package org.json; public class JSONArray { public int length(){return 0;} public JSONObject optJSONObject(int i){return null;} }',
    [`${pkg}/DesktopRemote.java`]: 'package app.morphe.extension.music.patches.jam; public class DesktopRemote { static boolean remote; public static boolean active(){return remote;} }',
    [`${pkg}/JamClock.java`]: 'package app.morphe.extension.music.patches.jam; public class JamClock { static long target=-1; public static long position(){return 5000;} public static boolean offerSeek(long p){target=p;return true;} }',
    [`${pkg}/RemoteNativeUi.java`]: 'package app.morphe.extension.music.patches.jam; public class RemoteNativeUi { public static long duration(){return 240000;} }',
    [`${pkg}/JamUI.java`]: 'package app.morphe.extension.music.patches.jam; public class JamUI { public static org.json.JSONObject latest=new org.json.JSONObject(); }',
    'app/morphe/extension/music/shared/VideoInformation.java': 'package app.morphe.extension.music.shared; public class VideoInformation { public static long target=-1; public static boolean seekTo(long p){target=p;return false;} }',
    [`${pkg}/LyricsSeekHarness.java`]: `package app.morphe.extension.music.patches.jam;
      import app.morphe.extension.music.shared.VideoInformation;
      public class LyricsSeekHarness {
        static void check(boolean ok){if(!ok)throw new AssertionError();}
        public static void main(String[] args){
          DesktopRemote.remote=true;
          check(RemoteLyricsSession.duration(30000)==240000);
          check(RemoteLyricsSession.seekTo(180000));
          check(JamClock.target==180000 && VideoInformation.target==-1);
          DesktopRemote.remote=false;
          check(RemoteLyricsSession.duration(30000)==30000);
          check(!RemoteLyricsSession.seekTo(12000));
          check(VideoInformation.target==12000 && JamClock.target==180000);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, source] of Object.entries(stubs)) {
    const path = `${root}/${name}`;
    mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, source); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteLyricsSession.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.LyricsSeekHarness`],
    { encoding: 'utf8', timeout: 15000 }), /PASS/);
});
