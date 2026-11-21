import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

test('auto-open lyrics is opt-in, player-only, and opens once per track entry', () => {
  const root = 'build/test/auto-lyrics', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/os/SystemClock.java': 'package android.os; public class SystemClock {public static long now=10000;public static long uptimeMillis(){return now;}}',
    'android/os/Looper.java': 'package android.os; public class Looper {public static Looper getMainLooper(){return new Looper();}}',
    'android/os/Handler.java': `package android.os; public class Handler {
      public static final java.util.List<Runnable> delayed=new java.util.ArrayList<>();
      public Handler(Looper looper){}
      public boolean post(Runnable runnable){runnable.run();return true;}
      public boolean postDelayed(Runnable runnable,long delay){delayed.add(runnable);return true;}
      public static void flush(){while(!delayed.isEmpty())delayed.remove(0).run();}
    }`,
    'android/content/Context.java': 'package android.content; public class Context {private final android.content.res.Resources resources=new android.content.res.Resources();public android.content.res.Resources getResources(){return resources;}}',
    'android/content/res/Resources.java': 'package android.content.res; public class Resources {public String getString(int id){return "Lyrics";}public android.util.DisplayMetrics getDisplayMetrics(){return new android.util.DisplayMetrics();}}',
    'android/util/DisplayMetrics.java': 'package android.util; public class DisplayMetrics {public float density=3f;}',
    'android/util/Log.java': 'package android.util; public class Log {public static int d(String t,String m){return 0;}public static int w(String t,String m,Throwable e){return 0;}}',
    'android/view/MotionEvent.java': `package android.view; public class MotionEvent {
      public static final int ACTION_DOWN=0,ACTION_UP=1; private final int action;
      private MotionEvent(int action){this.action=action;} public int getAction(){return action;} public void recycle(){}
      public static MotionEvent obtain(long down,long when,int action,float x,float y,int flags){return new MotionEvent(action);}
    }`,
    'android/view/View.java': `package android.view; public class View {
      public static final int VISIBLE=0,GONE=8;
      private final android.content.Context context=new android.content.Context();
      private int visibility=VISIBLE,width=100,height=50,windowVisibility=VISIBLE; private boolean attached=true,shown=true,clickable,enabled=true;
      private CharSequence description;
      public android.content.Context getContext(){return context;}
      public android.content.res.Resources getResources(){return context.getResources();}
      public int getVisibility(){return visibility;} public void setVisibility(int v){visibility=v;}
      public int getWidth(){return width;} public void setWidth(int w){width=w;}
      public int getHeight(){return height;} public void setHeight(int h){height=h;}
      public int getWindowVisibility(){return windowVisibility;}
      public boolean isAttachedToWindow(){return attached;} public void setAttached(boolean a){attached=a;}
      public boolean isShown(){return attached&&shown&&visibility==VISIBLE;} public void setShown(boolean s){shown=s;}
      public boolean isClickable(){return clickable;} public void setClickable(boolean c){clickable=c;}
      public boolean isEnabled(){return enabled;} public void setEnabled(boolean e){enabled=e;}
      public CharSequence getContentDescription(){return description;} public void setContentDescription(CharSequence d){description=d;}
      public boolean performClick(){return false;}
      public boolean dispatchTouchEvent(MotionEvent event){return false;}
      public boolean post(Runnable runnable){runnable.run();return true;}
      public static final class MeasureSpec {
        public static int getSize(int spec){return spec;}
        public static int makeMeasureSpec(int size,int mode){return size;}
      }
    }`,
    'android/view/ViewGroup.java': `package android.view; public class ViewGroup extends View {
      private final java.util.List<View> children=new java.util.ArrayList<>();
      public void addChild(View child){children.add(child);}
      public int getChildCount(){return children.size();}
      public View getChildAt(int index){return children.get(index);}
    }`,
    'org/json/JSONObject.java': `package org.json; public class JSONObject {
      java.util.Map<String,Object> v=new java.util.HashMap<>();public JSONObject put(String k,Object value){v.put(k,value);return this;}
      public String optString(String k,String d){return v.containsKey(k)?String.valueOf(v.get(k)):d;}
    }`,
    'app/morphe/extension/shared/settings/BooleanSetting.java': `package app.morphe.extension.shared.settings;
      public class BooleanSetting {
        private final String key; private boolean value;
        public BooleanSetting(String key,Boolean value,boolean reboot){this.key=key;this.value=value;}
        public Boolean get(){return value;} public void set(Boolean v){value=v;}
      }`,
    'app/morphe/extension/shared/ResourceUtils.java': 'package app.morphe.extension.shared; public class ResourceUtils {public static int getStringIdentifier(String name){return 1;}}',
    'app/morphe/extension/music/shared/VideoInformation.java': 'package app.morphe.extension.music.shared; public class VideoInformation {public static String videoId="video-1";public static String getVideoId(){return videoId;}}',
    'app/morphe/extension/music/patches/lyrics/ui/LyricsPanelInstaller.java': `package app.morphe.extension.music.patches.lyrics.ui;
      public class LyricsPanelInstaller {public static boolean open;public static int enabled;
        public static boolean isLyricsPanelOpen(){return open;}
        public static void enableLyricsButton(){enabled++;}}`,
    [`${pkg}/RemoteLyricsSession.java`]: `package app.morphe.extension.music.patches.jam;public class RemoteLyricsSession {
      public static String videoId(String local){return local;}
    }`,
    [`${pkg}/AutoLyricsHarness.java`]: `package app.morphe.extension.music.patches.jam;
      import android.os.Handler;
      import android.view.MotionEvent;
      import android.view.View;
      import android.view.ViewGroup;
      import app.morphe.extension.music.patches.lyrics.ui.LyricsPanelInstaller;
      import app.morphe.extension.music.shared.VideoInformation;

      public class AutoLyricsHarness {
        public enum State { a, b, c, g }

        static class Page extends ViewGroup {
          private Object bn;
          Page(State state){bn=state;}
          void state(State state){bn=state;}
        }

        static class LyricsButton extends View {
          int clicks;
          boolean touchOnly;
          LyricsButton(){setContentDescription("Lyrics");setClickable(true);}
          @Override public boolean performClick(){
            if (touchOnly) return false;
            clicks++;
            LyricsPanelInstaller.open=true;
            return true;
          }
          @Override public boolean dispatchTouchEvent(MotionEvent event){
            if (touchOnly && event.getAction()==MotionEvent.ACTION_UP) clicks++;
            return true;
          }
        }

        static void check(boolean ok){if(!ok)throw new AssertionError();}
        static void advance(){android.os.SystemClock.now+=500;}
        static void measure(Page page,int width,int height){advance();AutoLyrics.onMeasure(page,width,height);}

        public static void main(String[] args){
          Page page=new Page(State.c);
          LyricsButton button=new LyricsButton();
          page.addChild(button);

          // Default is off, so the player screen is left alone.
          AutoLyrics.ENABLED.set(false);
          measure(page,1080,2400);
          check(button.clicks==0 && page.isClickable()==false);

          AutoLyrics.ENABLED.set(true);
          // Miniplayer on a phone: nothing to open.
          page.state(State.b);
          measure(page,1080,2400);
          check(button.clicks==0);

          // Expanded player: click the native lyrics control once.
          page.state(State.c);
          measure(page,1080,2400);
          check(button.clicks==1 && LyricsPanelInstaller.open);
          check(LyricsPanelInstaller.enabled>0);

          // Re-measuring the same track must not reopen a panel the user closed.
          LyricsPanelInstaller.open=false;
          measure(page,1080,2400);
          check(button.clicks==1);

          // Leaving the player screen and returning allows one fresh open.
          page.state(State.b);
          measure(page,1080,2400);
          page.state(State.c);
          measure(page,1080,2400);
          check(button.clicks==2);

          // A track change keeps an already open panel; it does not tap again.
          VideoInformation.videoId="video-2";
          measure(page,1080,2400);
          check(button.clicks==2);
          // Once the user closes it, the next track opens it again.
          LyricsPanelInstaller.open=false;
          VideoInformation.videoId="video-3";
          measure(page,1080,2400);
          check(button.clicks==3);

          // Split screen keeps the player visible at intermediate states.
          LyricsPanelInstaller.open=false;
          VideoInformation.videoId="video-4";
          page.state(State.b);
          measure(page,3000,2000);
          check(button.clicks==4);
          // A hidden player is not a player screen.
          page.state(State.a);
          measure(page,3000,2000);
          check(button.clicks==4);
          // A tall but narrow window is still a phone layout.
          page.state(State.b);
          measure(page,2000,2000);
          check(button.clicks==4);

          // Retry until the native control exists.
          LyricsPanelInstaller.open=false;
          VideoInformation.videoId="video-5";
          Page empty=new Page(State.c);
          measure(empty,1080,2400);
          check(LyricsPanelInstaller.enabled>0);
          LyricsButton late=new LyricsButton();
          empty.addChild(late);
          Handler.flush();
          check(late.clicks==1);

          // Touch-only controls fall back to a synthetic tap.
          LyricsPanelInstaller.open=false;
          VideoInformation.videoId="video-6";
          Page touchPage=new Page(State.c);
          LyricsButton touchOnly=new LyricsButton();
          touchOnly.touchOnly=true;
          touchPage.addChild(touchOnly);
          measure(touchPage,1080,2400);
          check(touchOnly.clicks==1);

          // Disabling the switch stops new attempts.
          AutoLyrics.ENABLED.set(false);
          Page disabled=new Page(State.c);
          LyricsButton ignored=new LyricsButton();
          disabled.addChild(ignored);
          measure(disabled,1080,2400);
          check(ignored.clicks==0);

          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/AutoLyrics.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.AutoLyricsHarness`], { encoding: 'utf8' }), /PASS/);
});
