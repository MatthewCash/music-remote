import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('late local labels and artwork cannot overwrite resolved remote metadata', () => {
  const root = 'build/test/remote-metadata', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/content/res/Resources.java': `package android.content.res; public class Resources {
      public static class NotFoundException extends RuntimeException {} public String name;
      public String getResourceEntryName(int id){return name;}
    }`,
    'android/text/TextUtils.java': `package android.text; public class TextUtils {
      public static CharSequence stringOrSpannedString(CharSequence s){return s==null?"":s.toString();}
      public static boolean equals(CharSequence a,CharSequence b){return String.valueOf(a).equals(String.valueOf(b));}
    }`,
    'android/widget/TextView.java': `package android.widget; public class TextView {
      android.content.res.Resources resources=new android.content.res.Resources(); CharSequence text="";
      public TextView(String name){resources.name=name;} public android.content.res.Resources getResources(){return resources;}
      public int getId(){return 1;} public void setText(CharSequence value){text=value;} public CharSequence getText(){return text;}
    }`,
    'android/graphics/Bitmap.java': 'package android.graphics; public class Bitmap {}',
    'android/graphics/BitmapFactory.java': `package android.graphics; public class BitmapFactory {
      public static class Options {public boolean inJustDecodeBounds;public int outWidth,outHeight,inSampleSize;}
      public static Bitmap decodeByteArray(byte[] b,int o,int l,Options options){return new Bitmap();}
    }`,
    'android/graphics/drawable/Drawable.java': 'package android.graphics.drawable;public class Drawable {}',
    'android/graphics/drawable/BitmapDrawable.java': `package android.graphics.drawable; public class BitmapDrawable extends Drawable {
      public final android.graphics.Bitmap bitmap;public BitmapDrawable(Object r,android.graphics.Bitmap b){bitmap=b;}
    }`,
    'android/widget/ImageView.java': `package android.widget; public class ImageView {
      public boolean page;
      android.graphics.drawable.Drawable drawable;public Object getResources(){return null;}
      public android.graphics.drawable.Drawable getDrawable(){return drawable;} public void setImageDrawable(android.graphics.drawable.Drawable d){drawable=d;}
      public void setImageBitmap(android.graphics.Bitmap b){drawable=new android.graphics.drawable.BitmapDrawable(null,b);}
    }`,
    'android/util/Base64.java': `package android.util;public class Base64 {
      public static final int DEFAULT=0;public static byte[] decode(String s,int flags){return new byte[0];}
    }`,
    'androidx/annotation/Nullable.java': 'package androidx.annotation;public @interface Nullable {}',
    'app/morphe/extension/shared/Logger.java': `package app.morphe.extension.shared; public class Logger {
      public static void printInfo(java.util.function.Supplier<String> s,Exception e){throw new AssertionError(e);}
    }`,
    'app/morphe/extension/shared/Utils.java': `package app.morphe.extension.shared;public class Utils {
      public static void runOnMainThread(Runnable r){r.run();}
    }`,
    'app/morphe/extension/shared/requests/Requester.java': 'package app.morphe.extension.shared.requests;public class Requester {}',
    [`${pkg}/JamMirror.java`]: `package app.morphe.extension.music.patches.jam;public class JamMirror {
      public static boolean active,resolved;public static String title="Remote title",artist="Remote artist";
      public static boolean active(){return active;}public static boolean nativeMetadata(){return resolved;}
      public static String title(){return title;}public static String artist(){return artist;}
    }`,
    [`${pkg}/DesktopRemote.java`]: `package app.morphe.extension.music.patches.jam;public class DesktopRemote {
      public static boolean remote;public static boolean active(){return remote;}
    }`,
    [`${pkg}/RemoteLabels.java`]: `package app.morphe.extension.music.patches.jam;public class RemoteLabels {
      public static CharSequence text(android.widget.TextView view,boolean title,CharSequence text){
        return DesktopRemote.active()&&!title?"linked:"+text:text;
      }
    }`,
    [`${pkg}/JamUI.java`]: 'package app.morphe.extension.music.patches.jam;public class JamUI {public static Object latest;}',
    [`${pkg}/JamPanel.java`]: `package app.morphe.extension.music.patches.jam;public class JamPanel {
      public static String role="Idle";public static String role(Object ignored){return role;}
    }`,
    [`${pkg}/JamPalette.java`]: `package app.morphe.extension.music.patches.jam;public class JamPalette {
      public static void clear(){} public static void update(android.graphics.Bitmap b){}
    }`,
    [`${pkg}/RemoteCover.java`]: `package app.morphe.extension.music.patches.jam;public class RemoteCover {
      public static byte[] load(String s)throws java.io.IOException{return new byte[0];}
      public static android.graphics.Bitmap prepare(android.graphics.Bitmap b,String s){return b;}
    }`,
    [`${pkg}/RemoteCarousel.java`]: `package app.morphe.extension.music.patches.jam;public class RemoteCarousel {
      public static boolean page(android.widget.ImageView view){return view.page;}
    }`,
    [`${pkg}/RemoteCarouselArtwork.java`]: `package app.morphe.extension.music.patches.jam;public class RemoteCarouselArtwork {
      public static android.graphics.Bitmap choose(android.widget.ImageView view,android.graphics.Bitmap bitmap){return bitmap;}
    }`,
    [`${pkg}/MetadataHarness.java`]: `package app.morphe.extension.music.patches.jam;
      import android.widget.*;import android.graphics.*;public class MetadataHarness {
        static void check(boolean value){if(!value)throw new AssertionError();}
        public static void main(String[] args)throws Exception {
          TextView title=new TextView("title"),artist=new TextView("artist"),mini=new TextView("mini_player_title");
          JamMetadata.setText(title,"Local title");JamMetadata.setText(artist,"Local artist");JamMetadata.setText(mini,"Local mini");
          check(title.getText().toString().equals("Local title"));
          DesktopRemote.remote=true;JamMirror.active=true;JamMirror.resolved=true;
          for(int i=0;i<100;i++) {
            JamMetadata.setText(title,"Late local title");JamMetadata.setText(artist,"Late local artist");JamMetadata.setText(mini,"Late local mini");
            check(title.getText().toString().equals("Remote title"));check(mini.getText().toString().equals("Remote title"));
            check(artist.getText().toString().equals("linked:Remote artist"));
          }
          title.setText("Out-of-band local");JamMetadata.refresh();check(title.getText().toString().equals("Remote title"));
          JamMirror.title="Next remote";JamMetadata.refresh();check(title.getText().toString().equals("Next remote"));
          JamMirror.resolved=false;JamMetadata.setText(title,"Local again");check(title.getText().toString().equals("Next remote"));
          DesktopRemote.remote=false;JamMirror.active=false;JamMetadata.refresh();
          check(title.getText().toString().equals("Local title"));check(artist.getText().toString().equals("Local artist"));
          JamMetadata.setText(title,"New local");check(title.getText().toString().equals("New local"));
          ImageView cover=new ImageView();Bitmap local=new Bitmap(),remote=new Bitmap();cover.setImageBitmap(local);
          check(JamArtwork.choose(cover,local)==local);
          DesktopRemote.remote=true;JamPanel.role="Participant";
          check(JamArtwork.choose(cover,local)==null);
          java.lang.reflect.Field picture=JamArtwork.class.getDeclaredField("picture");picture.setAccessible(true);picture.set(null,remote);
          for(int i=0;i<100;i++)check(JamArtwork.choose(cover,local)==remote);
          ImageView previous=new ImageView(),next=new ImageView();previous.page=next.page=true;
          Bitmap previousCover=new Bitmap(),nextCover=new Bitmap();
          check(JamArtwork.choose(previous,previousCover)==previousCover);
          check(JamArtwork.choose(next,nextCover)==nextCover);
          java.lang.reflect.Field registered=JamArtwork.class.getDeclaredField("views");registered.setAccessible(true);
          check(!((java.util.Set<?>)registered.get(null)).contains(previous));
          check(!((java.util.Set<?>)registered.get(null)).contains(next));
          picture.set(null,null);check(JamArtwork.choose(cover,local)==null);
          DesktopRemote.remote=false;check(JamArtwork.choose(cover,local)==local);
          JamPanel.role="Idle";JamArtwork.clear();
          check(((android.graphics.drawable.BitmapDrawable)cover.getDrawable()).bitmap==local);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true });
    writeFileSync(path, content); paths.push(path);
  }
  const upstream = 'vendor/morphe-lyrics/extensions/music/src/main/java/app/morphe/extension/music/patches/jam/';
  execFileSync('javac', ['-d', root, ...paths, `${upstream}JamMetadata.java`, `${upstream}JamArtwork.java`]);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.MetadataHarness`], { encoding: 'utf8', timeout: 10000 }), /PASS/);
  const installer = readFileSync('android/install.py', 'utf8');
  assert.doesNotMatch(installer, /if \(JamMirror.nativeMetadata\(\)\) return;/);
});
