import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

test('foreground volume keys are remote-only, consume both halves, and preserve the original window callback', () => {
  const root = 'build/test/remote-volume', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/os/SystemClock.java': 'package android.os; public class SystemClock {public static long now=10000;public static long elapsedRealtime(){return now;}}',
    'android/view/KeyEvent.java': `package android.view; public class KeyEvent {
      public static final int ACTION_DOWN=0,ACTION_UP=1,KEYCODE_VOLUME_UP=24,KEYCODE_VOLUME_DOWN=25,KEYCODE_VOLUME_MUTE=164;
      int action,code,repeat; public KeyEvent(int a,int c,int r){action=a;code=c;repeat=r;}
      public int getKeyCode(){return code;} public int getAction(){return action;} public int getRepeatCount(){return repeat;}
    }`,
    'android/view/Window.java': `package android.view; public class Window {
      public interface Callback {boolean dispatchKeyEvent(KeyEvent event);int other();}
      Callback callback;public Window(Callback c){callback=c;} public Callback getCallback(){return callback;}public void setCallback(Callback c){callback=c;}
    }`,
    'android/widget/Toast.java': `package android.widget; public class Toast {
      public static final int LENGTH_SHORT=0;public static String last;
      public static Toast makeText(Object c,String s,int t){throw new AssertionError("Volume toast must not be shown");}public void show(){}
    }`,
    'org/json/JSONObject.java': `package org.json; public class JSONObject {
      java.util.Map<String,Object> v=new java.util.HashMap<>();public JSONObject put(String k,Object value){v.put(k,value);return this;}
      public JSONObject optJSONObject(String k){return (JSONObject)v.get(k);}public boolean optBoolean(String k){return Boolean.TRUE.equals(v.get(k));}
      public double optDouble(String k){Object value=v.get(k);return value instanceof Number?((Number)value).doubleValue():0;}
      public String optString(String k,String d){return v.containsKey(k)?String.valueOf(v.get(k)):d;}
    }`,
    [`${pkg}/JamUI.java`]: `package app.morphe.extension.music.patches.jam;public class JamUI {
      public static org.json.JSONObject latest=new org.json.JSONObject();public static org.json.JSONObject command(String op){return new org.json.JSONObject().put("op",op);}
    }`,
    [`${pkg}/DesktopRemote.java`]: `package app.morphe.extension.music.patches.jam;public class DesktopRemote {
      public static boolean remote,online=true;public static int calls;public static org.json.JSONObject command;public static String volumeError;
      public static void volumeStatus(String error){volumeError=error;}
      public static boolean active(){return remote;}public static boolean connected(){return online;}public static Object context(){return null;}
      public static void call(org.json.JSONObject c,java.util.function.Consumer<org.json.JSONObject> done){calls++;command=c;
        done.accept(new org.json.JSONObject().put("ok",true).put("volume",new org.json.JSONObject().put("available",true).put("level",0.65).put("muted",false)));}
    }`,
    [`${pkg}/VolumeHarness.java`]: `package app.morphe.extension.music.patches.jam;
      import android.view.*;import org.json.JSONObject;public class VolumeHarness {
        public static class Local implements Window.Callback {int keys;public boolean dispatchKeyEvent(KeyEvent e){keys++;return false;}public int other(){return 42;}}
        static void check(boolean ok){if(!ok)throw new AssertionError();}
        public static void main(String[] args){
          Local local=new Local();Window window=new Window(local);RemoteVolume.install(window);
          Window.Callback callback=window.getCallback();RemoteVolume.install(window);check(window.getCallback()==callback);
          check(!callback.dispatchKeyEvent(new KeyEvent(0,24,0)) && local.keys==1 && DesktopRemote.calls==0);
          Local replacement=new Local();window.setCallback(replacement);RemoteVolume.install(window);
          callback=window.getCallback();check(callback!=replacement);
          DesktopRemote.remote=true;
          JamUI.latest.put("volume",new JSONObject().put("available",true));
          check(callback.dispatchKeyEvent(new KeyEvent(0,24,0)) && DesktopRemote.calls==1 && local.keys==1 && replacement.keys==0);
          check(DesktopRemote.command.optDouble("delta")==2);
          check(DesktopRemote.volumeError==null);
          check(callback.dispatchKeyEvent(new KeyEvent(1,24,0)) && DesktopRemote.calls==1 && local.keys==1);
          check(callback.dispatchKeyEvent(new KeyEvent(0,164,1)) && DesktopRemote.calls==1);
          check(!callback.dispatchKeyEvent(new KeyEvent(0,30,0)) && replacement.keys==1);
          check(callback.other()==42);
          android.os.SystemClock.now+=100;
          check(callback.dispatchKeyEvent(new KeyEvent(0,25,0)) && DesktopRemote.command.optDouble("delta")==-2);
          DesktopRemote.online=false;android.os.SystemClock.now+=100;
          check(callback.dispatchKeyEvent(new KeyEvent(0,24,0)) && DesktopRemote.volumeError.contains("unavailable"));
          DesktopRemote.remote=false;check(!callback.dispatchKeyEvent(new KeyEvent(0,25,0)) && replacement.keys==2);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteVolume.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.VolumeHarness`], { encoding: 'utf8' }), /PASS/);
});
