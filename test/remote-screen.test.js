import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('screen stays awake only for online remote playback, including buffering, without touching native window flags', () => {
  const root = 'build/test/remote-screen';
  const pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/view/View.java': `package android.view; public class View {
      public static final int IMPORTANT_FOR_ACCESSIBILITY_NO=2;
      public boolean keep; public int changes; public Object tag;
      public View(){} public View(Object context){}
      public Object getContext(){return null;}
      public void setTag(Object value){tag=value;}
      public void setImportantForAccessibility(int value){}
      public View findViewWithTag(Object value){return value.equals(tag)?this:null;}
      public boolean getKeepScreenOn(){return keep;}
      public void setKeepScreenOn(boolean value){keep=value;changes++;}
    }`,
    'android/view/ViewGroup.java': `package android.view; public class ViewGroup extends View {
      public View child; public int adds;
      public static class LayoutParams {public LayoutParams(int w,int h){}}
      public void addView(View v,LayoutParams p){child=v;adds++;}
      public View findViewWithTag(Object tag){return child==null?null:child.findViewWithTag(tag);}
    }`,
    'org/json/JSONObject.java': `package org.json; public class JSONObject {
      private final java.util.Map<String,Object> values=new java.util.HashMap<>();
      public JSONObject put(String key,Object value){values.put(key,value);return this;}
      public JSONObject optJSONObject(String key){Object v=values.get(key);return v instanceof JSONObject ? (JSONObject)v : null;}
      public boolean optBoolean(String key){return Boolean.TRUE.equals(values.get(key));}
    }`,
    [`${pkg}/ScreenHarness.java`]: `package app.morphe.extension.music.patches.jam;
      import android.view.View; import org.json.JSONObject;
      public class ScreenHarness {
        static void check(boolean ok){if(!ok)throw new AssertionError();}
        public static void main(String[] args){
          View toggle=new View();
          JSONObject session=new JSONObject().put("online",true);
          JSONObject clock=new JSONObject().put("playing",true);
          JSONObject state=new JSONObject().put("session",session).put("clock",clock);
          RemoteScreen.update(toggle,true,state); check(toggle.keep && toggle.changes==1);
          RemoteScreen.update(toggle,true,state); check(toggle.changes==1);
          clock.put("playing",false); RemoteScreen.update(toggle,true,state);check(!toggle.keep);
          clock.put("buffering",true);RemoteScreen.update(toggle,true,state);check(toggle.keep);
          session.put("online",false);RemoteScreen.update(toggle,true,state);check(!toggle.keep);
          session.put("online",true);clock.put("playing",true);
          RemoteScreen.update(toggle,false,state);check(!toggle.keep);
          RemoteScreen.update(toggle,true,state);check(toggle.keep);
          RemoteScreen.update(toggle,true,new JSONObject());check(!toggle.keep);
          RemoteScreen.update(toggle,true,state);RemoteScreen.update(toggle,true,null);check(!toggle.keep);
          RemoteScreen.update(null,true,state);
          android.view.ViewGroup decor=new android.view.ViewGroup();
          RemoteScreen.attach(decor,true,state);check(decor.adds==1 && decor.child.keep);
          RemoteScreen.attach(decor,true,state);check(decor.adds==1);
          RemoteScreen.refresh(decor,false,state);check(!decor.child.keep);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteScreen.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.ScreenHarness`], { encoding: 'utf8' }), /PASS/);
  const desktop = readFileSync('android/overlay/DesktopRemote.java', 'utf8');
  assert.match(desktop, /remote = value;\s*updateScreen\(\)/);
  assert.match(desktop, /JamUI.remotePublish\(selection.project\(seek.project[^;]+;\s*updateScreen\(\)/);
});
