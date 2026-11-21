import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('mini-player labels never consume expansion taps or expose browse links; full-player links and Local state survive', () => {
  const root = 'build/test/remote-labels', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/content/res/Resources.java': `package android.content.res;public class Resources {
      public static class NotFoundException extends RuntimeException {}public String name;public String getResourceEntryName(int id){return name;}
    }`,
    'android/view/View.java': 'package android.view;public class View {}',
    'android/text/method/MovementMethod.java': 'package android.text.method;public interface MovementMethod {}',
    'android/text/method/LinkMovementMethod.java': `package android.text.method;public class LinkMovementMethod implements MovementMethod {
      public static LinkMovementMethod instance=new LinkMovementMethod();public static LinkMovementMethod getInstance(){return instance;}
    }`,
    'android/text/Spanned.java': 'package android.text;public interface Spanned extends CharSequence {int SPAN_EXCLUSIVE_EXCLUSIVE=33;}',
    'android/text/TextPaint.java': 'package android.text;public class TextPaint {public void setUnderlineText(boolean b){}}',
    'android/text/style/ClickableSpan.java': `package android.text.style;public abstract class ClickableSpan {
      public abstract void onClick(android.view.View v);public void updateDrawState(android.text.TextPaint p){}
    }`,
    'android/text/SpannableStringBuilder.java': `package android.text;public class SpannableStringBuilder implements Spanned {
      StringBuilder text=new StringBuilder();public int spans;public SpannableStringBuilder append(String s){text.append(s);return this;}
      public void setSpan(Object o,int a,int b,int flags){spans++;}public int length(){return text.length();}
      public char charAt(int i){return text.charAt(i);}public CharSequence subSequence(int a,int b){return text.subSequence(a,b);}public String toString(){return text.toString();}
    }`,
    'android/widget/TextView.java': `package android.widget;public class TextView extends android.view.View {
      public android.content.res.Resources resources=new android.content.res.Resources();public CharSequence text;public android.text.method.MovementMethod movement;
      public boolean clickable,longClickable,focusable;public TextView(String name){resources.name=name;}
      public android.content.res.Resources getResources(){return resources;}public int getId(){return 1;}
      public android.text.method.MovementMethod getMovementMethod(){return movement;}public void setMovementMethod(android.text.method.MovementMethod m){movement=m;if(m!=null)clickable=focusable=true;}
      public boolean isClickable(){return clickable;}public boolean isLongClickable(){return longClickable;}public boolean isFocusable(){return focusable;}
      public void setClickable(boolean b){clickable=b;}public void setLongClickable(boolean b){longClickable=b;}public void setFocusable(boolean b){focusable=b;}
      public void setText(CharSequence t){text=t;}
    }`,
    'org/json/JSONObject.java': `package org.json;public class JSONObject {
      java.util.Map<String,String> data=new java.util.HashMap<>();public JSONObject put(String k,String v){data.put(k,v);return this;}
      public String optString(String k){return data.getOrDefault(k,"");}
    }`,
    'org/json/JSONArray.java': `package org.json;public class JSONArray {
      java.util.List<JSONObject> rows=new java.util.ArrayList<>();public JSONArray put(JSONObject row){rows.add(row);return this;}
      public int length(){return rows.size();}public JSONObject optJSONObject(int i){return rows.get(i);}
    }`,
    [`${pkg}/DesktopRemote.java`]: 'package app.morphe.extension.music.patches.jam;public class DesktopRemote {static boolean active=true;public static boolean active(){return active;}}',
    [`${pkg}/JamMirror.java`]: `package app.morphe.extension.music.patches.jam;public class JamMirror {
      static boolean active(){return true;}static org.json.JSONArray byline(){return new org.json.JSONArray().put(new org.json.JSONObject().put("text","Global artist").put("browseId","UCartist"));}
    }`,
    [`${pkg}/JamPlayback.java`]: 'package app.morphe.extension.music.patches.jam;public class JamPlayback {static void browse(String id,String params){throw new AssertionError("Unexpected mini link");}}',
    [`${pkg}/RemoteBrowse.java`]: 'package app.morphe.extension.music.patches.jam;public class RemoteBrowse {public static Object command(String id,String params){return null;}}',
    [`${pkg}/LabelsHarness.java`]: `package app.morphe.extension.music.patches.jam;import android.widget.*;import android.text.*;import android.text.method.*;
      public class LabelsHarness {
        static void check(boolean value){if(!value)throw new AssertionError();}
        public static void main(String[] args){
          TextView mini=new TextView("mini_player_subtitle"),title=new TextView("mini_player_title"),page=new TextView("swipeable_mini_player_subtitle"),full=new TextView("artist");
          check(RemoteLabels.text(mini,false,"Mini artist").equals("Mini artist"));
          check(mini.movement==null&&!mini.clickable&&!mini.focusable);
          check(RemoteLabels.text(title,true,"Song").equals("Song"));check(!title.clickable);
          CharSequence links=RemoteLabels.text(full,false,"Fallback");check(links instanceof Spanned);
          check(((SpannableStringBuilder)links).spans==1&&full.movement==LinkMovementMethod.getInstance());
          SpannableStringBuilder nativeLinks=new SpannableStringBuilder().append("Adjacent artist");nativeLinks.setSpan(new Object(),0,8,33);
          page.movement=LinkMovementMethod.getInstance();page.clickable=page.longClickable=page.focusable=true;
          RemoteLabels.setMiniText(page,nativeLinks);check(page.text instanceof String&&page.text.equals("Adjacent artist"));
          check(page.movement==null&&!page.clickable&&!page.longClickable&&!page.focusable);
          // Later native label writes must not recapture the overridden state or consume taps.
          for(int i=0;i<100;i++)RemoteLabels.setMiniText(page,nativeLinks);
          DesktopRemote.active=false;
          check(RemoteLabels.text(full,false,"Local artist").equals("Local artist"));check(full.movement==null&&!full.clickable);
          RemoteLabels.text(mini,false,"Local mini");check(mini.movement==null&&!mini.clickable);
          RemoteLabels.setMiniText(page,nativeLinks);check(page.text==nativeLinks&&page.movement==LinkMovementMethod.getInstance());
          check(page.clickable&&page.longClickable&&page.focusable);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true }); writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteLabels.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.LabelsHarness`], { encoding: 'utf8' }), /PASS/);
  assert.match(readFileSync('android/overlay/RemoteCarouselInstaller.kt', 'utf8'), /setMiniText\(Landroid\/widget\/TextView;/);
  const playback = readFileSync('vendor/morphe-lyrics/extensions/music/src/main/java/app/morphe/extension/music/patches/jam/JamPlayback.java', 'utf8');
  assert.match(playback, /if \(!views.add\(value\)\) return;\s*if \(DesktopRemote.active\(\)\) DesktopRemote.refresh\(\)/);
});
