import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('Remote owns shared player state even when an existing Jam companion returns late poll results', () => {
  const source = readFileSync('vendor/morphe-lyrics/extensions/music/src/main/java/app/morphe/extension/music/patches/jam/JamUI.java', 'utf8');
  // Compile the actual publication methods, not a reimplementation of their guard.
  function method(signature) {
    const start = source.indexOf(signature); assert.ok(start >= 0, signature);
    const opening = source.indexOf('{', start); let depth = 1, end = opening + 1;
    for (; depth; end++) { if (source[end] === '{') depth++; else if (source[end] === '}') depth--; }
    return source.slice(start, end);
  }
  const methods = ['static void remotePublish(JSONObject value)', 'private static void publish(JSONObject value)',
    'private static void publishState(JSONObject value)', 'static void notifyState()'].map(method).join('\n');
  const root = 'build/test/remote-state', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'org/json/JSONObject.java': `package org.json;public class JSONObject {
      java.util.Map<String,Object> values=new java.util.HashMap<>();
      public JSONObject put(String key,Object value){values.put(key,value);return this;}
      public JSONObject optJSONObject(String key){return (JSONObject)values.get(key);}
      public String optString(String key){return String.valueOf(values.getOrDefault(key,""));}
    }`,
    [`${pkg}/DesktopRemote.java`]: `package app.morphe.extension.music.patches.jam;public class DesktopRemote {
      static boolean remote;static final Object context=new Object();static boolean active(){return remote;}static Object context(){return context;}
    }`,
    [`${pkg}/JamArtwork.java`]: `package app.morphe.extension.music.patches.jam;public class JamArtwork {
      static int clears;static void clear(){clears++;}
    }`,
    [`${pkg}/JamClock.java`]: `package app.morphe.extension.music.patches.jam;public class JamClock {
      static int samples;static org.json.JSONObject latest;static void accept(org.json.JSONObject value){samples++;latest=value;}
    }`,
    [`${pkg}/JamMirror.java`]: `package app.morphe.extension.music.patches.jam;public class JamMirror {
      static int samples;static org.json.JSONObject latest;static void accept(Object context,org.json.JSONObject value){samples++;latest=value;}
    }`,
    [`${pkg}/JamUI.java`]: `package app.morphe.extension.music.patches.jam;
      import java.util.*;import java.util.function.Consumer;import org.json.JSONObject;
      public class JamUI {
        static JSONObject latest;static Object application;static final List<Consumer<JSONObject>> observers=new ArrayList<>();
        static void local(JSONObject value){publish(value);}
        ${methods}
      }`,
    [`${pkg}/StateHarness.java`]: `package app.morphe.extension.music.patches.jam;
      import org.json.JSONObject;public class StateHarness {
        static void check(boolean value){if(!value)throw new AssertionError();}
        static JSONObject state(String role,String track){return new JSONObject().put("session",new JSONObject().put("role",role)).put("track",track);}
        public static void main(String[] args) {
          JSONObject local=state("Participant","local song"),idle=state("Idle",""),host=state("Host","local song");
          JamUI.local(local);check(JamUI.latest==local);
          // A companion poll may already be in flight at the moment Remote is selected.
          Runnable delayed=()->JamUI.local(idle);
          DesktopRemote.remote=true;
          int clears=JamArtwork.clears,previous=JamClock.samples;
          final JSONObject[] observed={null};JamUI.observers.add(value->observed[0]=value);
          for(int i=0;i<100;i++) {
            JSONObject remote=state("Participant","remote song "+i);
            JamUI.remotePublish(remote);
            delayed.run();JamUI.local(host);JamUI.local(local);
            check(JamUI.latest==remote && JamClock.latest==remote && JamMirror.latest==remote && observed[0]==remote);
            check(JamClock.samples==previous+i+1 && JamMirror.samples==previous+i+1 && JamArtwork.clears==clears);
          }
          // Explicit desktop joining/offline state still publishes, even with Remote active.
          JSONObject joining=state("Joining","");JamUI.remotePublish(joining);
          check(JamUI.latest==joining && JamArtwork.clears==clears+1);
          DesktopRemote.remote=false;JamUI.remotePublish(idle);JamUI.local(local);
          check(JamUI.latest==local && JamClock.latest==local && observed[0]==local);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths]);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.StateHarness`], { encoding: 'utf8' }), /PASS/);
  const poll = source.slice(source.indexOf('private static final Runnable poll ='));
  assert.match(poll, /public void run\(\) \{\s*if \(DesktopRemote.active\(\)\) \{[\s\S]*?main.postDelayed\(this, 1000\);\s*return;/);
  const installer = readFileSync('android/install.py', 'utf8');
  assert.ok(installer.includes('if (DesktopRemote.active()) return;\n        publishState(value);'));
});
