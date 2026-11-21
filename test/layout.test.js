import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

const stubs = {
  'android/content/Context.java': 'package android.content; public class Context { public String getPackageName(){return "app.morphe.remote.music";} }',
  'android/content/res/Resources.java': 'package android.content.res; public class Resources { public android.util.DisplayMetrics getDisplayMetrics(){return new android.util.DisplayMetrics();} public int getIdentifier(String n,String t,String p){return n.equals("watch_engagement_panel") ? 1 : 0;} }',
  'android/util/DisplayMetrics.java': 'package android.util; public class DisplayMetrics { public float density = 3f; }',
  'android/util/Log.java': 'package android.util; public class Log { public static int d(String tag, String message){return 0;} public static int w(String tag, String message, Throwable error){return 0;} }',
  'android/view/Gravity.java': 'package android.view; public class Gravity { public static final int TOP = 48, BOTTOM = 80, START = 8388611, END = 8388613; }',
  'android/view/View.java': `package android.view;
    public class View {
      public static final int VISIBLE = 0, GONE = 8, NO_ID = -1;
      public static final int IMPORTANT_FOR_ACCESSIBILITY_YES = 2;
      public static class MeasureSpec {
        public static final int EXACTLY = 1073741824, AT_MOST = -2147483648, UNSPECIFIED = 0;
        public static int getMode(int spec){ return spec & 0xc0000000; }
        public static int getSize(int spec){ return spec & 0x3fffffff; }
        public static int makeMeasureSpec(int size, int mode){ return mode | (size & 0x3fffffff); }
      }
      public interface OnAttachStateChangeListener {
        void onViewAttachedToWindow(View v);
        void onViewDetachedFromWindow(View v);
      }
      public final java.util.List<OnAttachStateChangeListener> listeners = new java.util.ArrayList<>();
      public int visibility = VISIBLE, left, top, width, height, measuredWidth, measuredHeight, importance;
      public float alpha = 1f, translationX;
      public android.content.Context context = new android.content.Context();
      public android.content.res.Resources resources = new android.content.res.Resources();
      public android.view.ViewGroup.LayoutParams layoutParams;
      public View parent;
      public View getParent(){ return parent; }
      public android.content.Context getContext(){ return context; }
      public android.content.res.Resources getResources(){ return resources; }
      public android.view.ViewGroup.LayoutParams getLayoutParams(){ return layoutParams; }
      public View getRootView(){ return this; }
      public View findViewById(int id){ return null; }
      public int getLeft(){ return left; } public int getTop(){ return top; }
      public int getWidth(){ return width; } public int getHeight(){ return height; }      public int getMeasuredWidth(){ return measuredWidth; }
      public int getId(){ return NO_ID; }
      public int getMeasuredHeight(){ return measuredHeight; }
      public int getVisibility(){ return visibility; }
      public void setVisibility(int v){ visibility = v; }
      public void setTranslationY(float v){}
      public void setLayoutParams(android.view.ViewGroup.LayoutParams params){ layoutParams = params; }
      public int getImportantForAccessibility(){ return importance; }
      public void setImportantForAccessibility(int v){ importance = v; }
      public void setTranslationX(float v){ translationX = v; }
      public void setAlpha(float v){ alpha = v; }
      public void measure(int w, int h){}
      public void requestLayout(){}
      public static final java.util.List<Runnable> posted = new java.util.ArrayList<>();
      public boolean post(Runnable r){ posted.add(r); return true; }
      public void layout(int l, int t, int r, int b){}
      public void addOnAttachStateChangeListener(OnAttachStateChangeListener l){ listeners.add(l); }
      public void removeOnAttachStateChangeListener(OnAttachStateChangeListener l){ listeners.remove(l); }
      public void detach(){ for (OnAttachStateChangeListener l : listeners.toArray(new OnAttachStateChangeListener[0])) l.onViewDetachedFromWindow(this); }
    }`,
  'android/view/ViewGroup.java': `package android.view;
    public abstract class ViewGroup extends View {
      public boolean clipToPadding = true;
      public boolean getClipToPadding(){return clipToPadding;}
      public void setClipToPadding(boolean value){clipToPadding=value;}
      public int getChildCount(){ return 0; }
      public View getChildAt(int index){ return null; }
      public static class LayoutParams {
        public static final int MATCH_PARENT = -1, WRAP_CONTENT = -2;
        public int width, height, gravity;
        public LayoutParams(int width, int height){ this.width = width; this.height = height; }
      }
    }`,
  // The native package cannot import default-package stubs, so the state enum is nested.
  'com/google/android/apps/youtube/music/watchpage/ui/WatchWhileLayout.java': `package com.google.android.apps.youtube.music.watchpage.ui;
    import android.view.View;
    import android.view.ViewGroup;
    public class WatchWhileLayout extends ViewGroup {
      public static final class njd {
        public static final njd a = new njd("DISMISSED"), b = new njd("MINIMIZED"),
            c = new njd("MAXIMIZED_NOW_PLAYING"), g = new njd("FULLSCREEN");
        public final String name;
        njd(String name){ this.name = name; }
      }
      public njd bn;
      public Object bx;
      public int aH = 112, be = 8, bAnswer = 200, jCount = 0, pCount = 0;
      public float bo = 0f;
      public njd lastJ;
      public Object aF;
      public Sheet aE = new Sheet();
      public static class Sheet { public int D = 4; }
      public View af, ap, ah, engagement;
      @Override public View findViewById(int id){return id == 1 ? engagement : null;}
      public int C(){return 53;}
      public void J(njd state){ jCount++; lastJ = state; aE.D = 2; }
      public Integer B(){ return bAnswer; }
      public void P(){ pCount++; }
    }`,
  // Default package: RemoteLayout loads "rqu" through Class.forName without a package.
  'rqu.java': `public class rqu {
    public final Object a, b;
    public int l, m, p, o, n, k;
    public rqu(Object watch, Object owner){ a = watch; b = owner; }
    public void l(int w, int h){ l++; } public void m(int h){ m++; } public void p(float f){ p++; }
    public void o(){ o++; } public void n(){ n++; } public void k(){ k++; }
  }`,
  'rqx.java': `public class rqx extends rqu {
    public rqx(Object watch, Object owner){ super(watch, owner); }
  }`,
  'hqx.java': `public class hqx { public int last = -1; public void t(int height){ last = height; } }`,
};

test('split layout replays native geometry only on real changes', () => {
  const root = 'build/test/layout';
  const paths = [];
  for (const [name, source] of Object.entries(stubs)) {
    const path = `${root}/${name}`;
    mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, source);
    paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteLayout.java', 'test/LayoutHarness.java']);
  assert.match(execFileSync('java', ['-cp', root, 'app.morphe.extension.music.patches.jam.LayoutHarness'], { encoding: 'utf8', timeout: 15000 }), /PASS/);
});
