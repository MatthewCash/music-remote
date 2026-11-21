import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('remote skip buttons ignore local queue dimming, track connectivity, and restore Local state', () => {
  const root = 'build/test/remote-controls', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/content/Context.java': 'package android.content;public class Context{public String getPackageName(){return "test";}}',
    'android/content/res/Resources.java': `package android.content.res;public class Resources {
      java.util.Map<String,Integer> ids=new java.util.HashMap<>();java.util.Map<Integer,String> names=new java.util.HashMap<>();
      public int getIdentifier(String s,String type,String p){String k=type+":"+s;if(!ids.containsKey(k)){int id=ids.size()+1;ids.put(k,id);names.put(id,s);}return ids.get(k);}
      public String getString(int id){return names.get(id);}
    }`,
    'android/view/View.java': `package android.view;public class View {
      public float alpha=.38f;public boolean enabled=true;public CharSequence description="local disabled";
      public android.content.res.Resources resources=new android.content.res.Resources();public java.util.Map<Integer,View> children=new java.util.HashMap<>();
      public android.content.res.Resources getResources(){return resources;}public android.content.Context getContext(){return new android.content.Context();}
      public View findViewById(int id){return children.get(id);}public float getAlpha(){return alpha;}public void setAlpha(float a){alpha=a;}
      public boolean isEnabled(){return enabled;}public void setEnabled(boolean e){enabled=e;}
      public CharSequence getContentDescription(){return description;}public void setContentDescription(CharSequence d){description=d;}
    }`,
    'org/json/JSONObject.java': `package org.json;public class JSONObject {
      public JSONObject optJSONObject(String key){return this;}public boolean optBoolean(String key,boolean fallback){return true;}
    }`,
    [`${pkg}/DesktopRemote.java`]: `package app.morphe.extension.music.patches.jam;public class DesktopRemote {
      public static boolean active,online=true;public static boolean active(){return active;}public static boolean connected(){return online;}
    }`,
    [`${pkg}/JamUI.java`]: 'package app.morphe.extension.music.patches.jam;public class JamUI {public static org.json.JSONObject latest=new org.json.JSONObject();}',
    [`${pkg}/ControlsHarness.java`]: `package app.morphe.extension.music.patches.jam;import android.view.View;
      public class ControlsHarness {static void check(boolean b){if(!b)throw new AssertionError();}
      public static void main(String[] args){View root=new View();
        for(String name:new String[]{"player_control_next_button","player_control_previous_button","mini_player_next_button","mini_player_previous_button"}){
          View button=new View();root.children.put(root.getResources().getIdentifier(name,"id","test"),button);
        }
        RemoteControls.render(root);for(View b:root.children.values())check(b.alpha==.38f);
        DesktopRemote.active=true;
        for(int i=0;i<100;i++){for(View b:root.children.values())b.alpha=.38f;RemoteControls.render(root);
          for(View b:root.children.values())check(b.alpha==1f&&b.enabled&&b.description.toString().endsWith("_enabled"));}
        DesktopRemote.online=false;RemoteControls.render(root);for(View b:root.children.values())check(b.alpha==.38f&&!b.enabled&&b.description.toString().endsWith("_disabled"));
        DesktopRemote.active=false;RemoteControls.restore();for(View b:root.children.values())check(b.alpha==.38f&&b.enabled&&b.description.equals("local disabled"));
        System.out.println("PASS");}}
    `,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true }); writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteControls.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.ControlsHarness`], { encoding: 'utf8' }), /PASS/);
  const installer = readFileSync('android/overlay/RemoteNativeUiInstaller.kt', 'utf8');
  assert.match(installer, /renderControls.setName\("patch_remoteLocalControls"\)/);
  assert.match(installer, /controls.addBridge\(renderControlsName, emptyList\(\), "V", 1/);
});
