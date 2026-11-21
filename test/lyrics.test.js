import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

test('remote lyrics reject stale lookups, reuse matching data, and restore local panels', () => {
  const root = 'build/test/lyrics';
  const stubs = {
    'android/content/res/Resources.java': 'package android.content.res; public class Resources { public String getResourceEntryName(int id){return id==1 ? "watch_engagement_panel" : "app_engagement_panel";} }',
    'android/view/View.java': 'package android.view; public class View { public float alpha=1; public int id=1; public void setAlpha(float v){alpha=v;} public int getId(){return id;} public android.content.res.Resources getResources(){return new android.content.res.Resources();} }',
    'android/util/Log.java': 'package android.util; public class Log { public static int d(String t,String m){return 0;} public static int w(String t,String m,Throwable e){return 0;} }',
    'app/morphe/extension/shared/Utils.java': `package app.morphe.extension.shared;
      public class Utils {
        public static final java.util.concurrent.BlockingQueue<Runnable> main = new java.util.concurrent.LinkedBlockingQueue<>();
        public static void runOnMainThread(Runnable r){main.add(r);}
      }`,
    'app/morphe/extension/music/patches/jam/DesktopRemote.java': `package app.morphe.extension.music.patches.jam;
      public class DesktopRemote { public static boolean remote; public static boolean active(){return remote;} }`,
    'app/morphe/extension/music/patches/jam/RemoteLyricsSession.java': `package app.morphe.extension.music.patches.jam;
      public class RemoteLyricsSession { static boolean owns; static boolean ownsOpenPanel(){return owns;} }`,
  };
  const paths = [];
  for (const [name, source] of Object.entries(stubs)) {
    const path = `${root}/${name}`;
    mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, source); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteLyrics.java', 'test/LyricsHarness.java']);
  assert.match(execFileSync('java', ['-cp', root, 'app.morphe.extension.music.patches.jam.LyricsHarness'],
    { encoding: 'utf8', timeout: 15000 }), /PASS/);
});
