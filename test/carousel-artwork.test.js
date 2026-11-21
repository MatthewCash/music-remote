import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('carousel covers are per-row, cleaned before display, aspect-correct during dragging, and reject recycled-view results', () => {
  const root = 'build/test/carousel-artwork', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/content/Context.java': 'package android.content;public class Context {public String getPackageName(){return "test";}}',
    'android/content/res/Resources.java': 'package android.content.res;public class Resources {public int getIdentifier(String a,String b,String c){return 1;}}',
    'android/view/ViewParent.java': 'package android.view;public interface ViewParent {}',
    'android/view/View.java': `package android.view;public class View implements ViewParent {
      public ViewParent parent;public View child;public ViewParent getParent(){return parent;}public View findViewById(int id){return child;}
      public ViewTreeObserver observer=new ViewTreeObserver();public ViewTreeObserver getViewTreeObserver(){return observer;}
      public android.content.Context getContext(){return new android.content.Context();}public android.content.res.Resources getResources(){return new android.content.res.Resources();}
    }`,
    'android/view/ViewGroup.java': 'package android.view;public class ViewGroup extends View {public int getChildCount(){return child==null?0:1;}public View getChildAt(int i){return child;}}',
    'android/view/ViewTreeObserver.java': `package android.view;public class ViewTreeObserver {
      public interface OnPreDrawListener {boolean onPreDraw();}public OnPreDrawListener listener;
      public void addOnPreDrawListener(OnPreDrawListener l){listener=l;}
    }`,
    'android/graphics/drawable/Drawable.java': 'package android.graphics.drawable;public class Drawable {}',
    'android/widget/ImageView.java': `package android.widget;public class ImageView extends android.view.View {
      public enum ScaleType {FIT_CENTER,CENTER_CROP}public ScaleType scale;public android.graphics.Bitmap bitmap;
      public ScaleType getScaleType(){return scale;}
      public android.graphics.drawable.Drawable drawable;public android.graphics.drawable.Drawable getDrawable(){return drawable;}
      public void setScaleType(ScaleType s){scale=s;}public void setImageBitmap(android.graphics.Bitmap b){bitmap=b;drawable=b==null?null:new android.graphics.drawable.Drawable();}
    }`,
    'android/graphics/Bitmap.java': `package android.graphics;public class Bitmap {
      public int w,h;public String source;public Bitmap(int w,int h,String source){this.w=w;this.h=h;this.source=source;}
      public int getWidth(){return w;}public int getHeight(){return h;}
    }`,
    'android/graphics/BitmapFactory.java': `package android.graphics;public class BitmapFactory {
      public static class Options {public boolean inJustDecodeBounds;public int outWidth,outHeight,inSampleSize;}
      public static Bitmap decodeByteArray(byte[] b,int off,int len,Options o){o.outWidth=1600;o.outHeight=900;
        return o.inJustDecodeBounds?null:new Bitmap(1600,900,new String(b,java.nio.charset.StandardCharsets.UTF_8));}
    }`,
    'app/morphe/extension/shared/Logger.java': 'package app.morphe.extension.shared;public class Logger {public static void printInfo(java.util.function.Supplier<String> s,Exception e){throw new AssertionError(e);}}',
    'app/morphe/extension/shared/Utils.java': `package app.morphe.extension.shared;public class Utils {
      public static java.util.concurrent.BlockingQueue<Runnable> main=new java.util.concurrent.LinkedBlockingQueue<>();
      public static void runOnMainThread(Runnable r){main.add(r);}
    }`,
    [`${pkg}/DesktopRemote.java`]: 'package app.morphe.extension.music.patches.jam;public class DesktopRemote {static boolean remote=true;public static boolean active(){return remote;}}',
    [`${pkg}/JamMirror.java`]: 'package app.morphe.extension.music.patches.jam;public class JamMirror {static String carouselThumbnail(int i){return "source-"+i;}}',
    [`${pkg}/RemoteCover.java`]: `package app.morphe.extension.music.patches.jam;public class RemoteCover {
      static byte[] load(String source){return source.getBytes(java.nio.charset.StandardCharsets.UTF_8);}
      static android.graphics.Bitmap prepare(android.graphics.Bitmap b,String source){return new android.graphics.Bitmap(source.equals("source-2")?600:900,900,source);}
    }`,
    [`${pkg}/ArtworkHarness.java`]: `package app.morphe.extension.music.patches.jam;import android.widget.*;import android.view.*;import android.graphics.*;
      import app.morphe.extension.shared.Utils;public class ArtworkHarness {
        static class Aspect extends ViewGroup implements RemoteCarouselArtwork.Aspect {float ratio;public void patch_remoteAspect(float r){ratio=r;}}
        static void check(boolean v){if(!v)throw new AssertionError();}
        static void finish()throws Exception {Runnable r=Utils.main.poll(3,java.util.concurrent.TimeUnit.SECONDS);check(r!=null);r.run();}
        public static void main(String[] args)throws Exception {try {
          Aspect first=new Aspect(),second=new Aspect();ImageView previous=new ImageView(),next=new ImageView();
          first.child=previous;previous.parent=first;second.child=next;next.parent=second;
          RemoteCarouselArtwork.bind(first,0);RemoteCarouselArtwork.bind(second,1);
          check(first.ratio==1f&&second.ratio==1f);finish();finish();
          check(previous.bitmap.source.equals("source-0")&&next.bitmap.source.equals("source-1"));
          check(previous.bitmap.w==previous.bitmap.h&&first.ratio==1f); // padded video cleaned
          first.ratio=16f/9;previous.scale=ImageView.ScaleType.CENTER_CROP;
          RemoteCarouselArtwork.layout(first);check(first.ratio==1f&&previous.scale==ImageView.ScaleType.FIT_CENTER);
          check(RemoteCarouselArtwork.choose(previous,new Bitmap(1600,900,"native-bars"))==previous.bitmap);
          check(RemoteCarouselArtwork.owns(previous)); // native thumbnail loader must not run for this page
          check(previous.observer.listener==null); // never cancel or delay animation drawing passes
          first.ratio=RemoteCarouselArtwork.ratio(first,16f/9);check(first.ratio==1f);
          RemoteCarouselArtwork.bind(first,2);RemoteCarouselArtwork.bind(first,1);finish();
          check(previous.bitmap.source.equals("source-1")); // late row 2 does not overwrite recycled row
          RemoteCarouselArtwork.bind(first,2);check(first.ratio==600f/900); // genuine non-square cover keeps aspect
          DesktopRemote.remote=false;RemoteCarouselArtwork.bind(first,0);
          Bitmap local=new Bitmap(1600,900,"local");check(RemoteCarouselArtwork.choose(previous,local)==local);
          check(!RemoteCarouselArtwork.owns(previous));check(RemoteCarouselArtwork.ratio(first,16f/9)==16f/9);
          System.out.println("PASS");
        } finally {java.lang.reflect.Field loader=RemoteCarouselArtwork.class.getDeclaredField("loader");loader.setAccessible(true);
          ((java.util.concurrent.ExecutorService)loader.get(null)).shutdownNow();}}
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true }); writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteCarouselArtwork.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.ArtworkHarness`], { encoding: 'utf8', timeout: 10000 }), /PASS/);
  const installer = readFileSync('android/overlay/RemoteCarouselInstaller.kt', 'utf8');
  assert.match(installer, /patch_remoteLocalGeometry/);
  assert.match(installer, /\$ARTWORK->layout/);
  assert.match(installer, /cmpl-float v0, v0, p1/);
  assert.match(installer, /\$ARTWORK->owns/);
  assert.match(installer, /invoke-virtual \{p0\}, Lbdrc;->b\(\)V/);
  assert.doesNotMatch(readFileSync('android/overlay/RemoteCarouselArtwork.java', 'utf8'), /addOnPreDrawListener|return false;.*Draw/);
});
