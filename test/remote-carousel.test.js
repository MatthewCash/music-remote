import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync, readFileSync } from 'node:fs';

test('native carousel uses distinct remote rows, routes user selections only, and restores Local presentation', () => {
  const root = 'build/test/remote-carousel', pkg = 'app/morphe/extension/music/patches/jam';
  const upstream = 'vendor/morphe-lyrics/extensions/music/src/main/java/app/morphe/extension/music/patches/jam/';
  const choose = readFileSync(`${upstream}JamPlayback.java`, 'utf8').match(/public static Object chooseItem\(Object local\) \{[\s\S]*?\n    }/)[0];
  const sources = {
    'android/content/res/Resources.java': `package android.content.res;public class Resources {
      public static class NotFoundException extends RuntimeException{} public String name;public String getResourceEntryName(int id){return name;}
    }`,
    'android/view/ViewParent.java': 'package android.view;public interface ViewParent {}',
    'android/view/View.java': `package android.view;public class View implements ViewParent {
      public ViewParent parent;public android.content.res.Resources res=new android.content.res.Resources();
      public View(String name){res.name=name;}public ViewParent getParent(){return parent;}public int getId(){return 1;}
      public android.content.res.Resources getResources(){return res;}
    }`,
    'androidx/annotation/NonNull.java': 'package androidx.annotation;public @interface NonNull {}',
    'app/morphe/extension/shared/Logger.java': `package app.morphe.extension.shared;public class Logger {
      public static void printInfo(java.util.function.Supplier<String> s,Exception e){}
    }`,
    [`${pkg}/DesktopRemote.java`]: `package app.morphe.extension.music.patches.jam;public class DesktopRemote {
      static boolean remote;public static boolean active(){return remote;}public static Object context(){return null;}
    }`,
    [`${pkg}/JamMirror.java`]: `package app.morphe.extension.music.patches.jam;public class JamMirror {
      static NativeQueueList rows;static int index=1;static NativeQueueList carousel(){return rows;}
      public static int current(Object list){return list==rows?index:-2;}public static Object now(){return rows==null?null:rows.get(index);}
      public static boolean remove(Object item){throw new AssertionError("Local mutation");}
      public static boolean move(Object list,int from,int to){throw new AssertionError("Local mutation");}
    }`,
    [`${pkg}/JamPlayback.java`]: `package app.morphe.extension.music.patches.jam;public class JamPlayback {${choose}}`,
    [`${pkg}/YouTubeMusicBridge.java`]: `package app.morphe.extension.music.patches.jam;public class YouTubeMusicBridge {
      public interface QueueAccess {long patch_jamItemId(Object item);String patch_jamVideoId(Object item);}
      static QueueAccess access(){return new QueueAccess(){public long patch_jamItemId(Object i){return ((Row)i).id;}
      public String patch_jamVideoId(Object i){return ((Row)i).video;}};}
    }`,
    [`${pkg}/JamUI.java`]: `package app.morphe.extension.music.patches.jam;public class JamUI {
      static int calls;static boolean fail;static Command last;static java.util.function.Consumer<Object> done;
      public static Command command(String name){return new Command(name);}static class Command {
        String name;java.util.Map<String,Object> fields=new java.util.HashMap<>();Command(String n){name=n;}
        Command put(String key,Object value){fields.put(key,value);return this;}
      }
      static void call(Object context,Command c,java.util.function.Consumer<Object> callback){calls++;last=c;if(fail)throw new IllegalStateException();done=callback;}
    }`,
    [`${pkg}/Row.java`]: `package app.morphe.extension.music.patches.jam;class Row {
      long id;String video,art;Row(long id,String video,String art){this.id=id;this.video=video;this.art=art;}
    }`,
    [`${pkg}/CarouselHarness.java`]: `package app.morphe.extension.music.patches.jam;import java.util.*;import android.view.View;
      public class CarouselHarness {
        static class NativeList implements RemoteCarousel.Items {Object[] rows={new Object(),new Object()};public Object get(int i){return rows[i];}int size(){return rows.length;}}
        static void check(boolean value){if(!value)throw new AssertionError();}
        static class Controller implements RemoteCarousel.Controller {int calls,index;public void patch_remoteCarousel(int i){calls++;index=i;
          check(RemoteCarousel.selected(this,i)==DesktopRemote.active());}}
        public static void main(String[] args) {
          NativeList local=new NativeList();check(!((Object)local instanceof java.util.List));
          check(RemoteCarousel.list(local)==local);check(!RemoteCarousel.selected(local,1));
          DesktopRemote.remote=true;check(RemoteCarousel.count()==0);check(RemoteCarousel.list(local)!=local);
          Row before=new Row(10,"same-video","previous-cover"),current=new Row(11,"other-video","current-cover"),after=new Row(12,"same-video","next-cover");
          JamMirror.rows=new NativeQueueList();JamMirror.rows.replace(List.of(before,current,after));
          Object list=RemoteCarousel.list(local);check(list==JamMirror.rows);check(RemoteCarousel.count()==3);
          check(RemoteCarousel.item(list,0)==before);check(RemoteCarousel.item(list,2)==after);
          check(JamPlayback.chooseItem(before)==before);check(JamPlayback.chooseItem(after)==after);
          check(!before.art.equals(current.art)&&!after.art.equals(current.art));
          Controller controller=new Controller();RemoteCarousel.capture(controller);check(controller.index==1&&JamUI.calls==0);
          Object full=new Object(),mini=new Object();
          check(RemoteCarousel.selected(full,2));check(JamUI.calls==0); // programmatic update
          RemoteCarousel.state(full,1);RemoteCarousel.state(full,2);check(RemoteCarousel.selected(full,2));
          check(JamUI.calls==1&&JamUI.last.name.equals("PLAY")&&JamUI.last.fields.get("item").equals("12"));
          check(JamMirror.index==1&&local.size()==2); // never optimistically mutates local or authoritative state
          check(RemoteCarousel.selected(full,2));check(JamUI.calls==1); // duplicate callback
          JamMirror.index=2;JamUI.done.accept(null);check(controller.index==2&&JamUI.calls==1);
          RemoteCarousel.state(mini,1);check(RemoteCarousel.selected(mini,0));check(JamUI.calls==2&&JamUI.last.fields.get("item").equals("10"));
          JamUI.fail=true;RemoteCarousel.state(full,1);check(RemoteCarousel.selected(full,1));check(controller.index==2);
          RemoteCarousel.state(full,1);RemoteCarousel.state(full,0);RemoteCarousel.selected(full,1);check(JamUI.calls==3);
          RemoteCarousel.state(full,1);RemoteCarousel.selected(full,99);check(JamUI.calls==3);
          View page=new View("swipeable_thumbnail"),miniPage=new View("swipeable_mini_player_thumbnail"),normal=new View("album_art");
          check(RemoteCarousel.page(page)&&RemoteCarousel.page(miniPage)&&!RemoteCarousel.page(normal));
          DesktopRemote.remote=false;check(RemoteCarousel.list(local)==local);check(RemoteCarousel.item(local,1)==local.get(1));
          check(!RemoteCarousel.selected(full,0));check(JamPlayback.chooseItem(before)==after); // existing Jam behavior retained
          JamMirror.rows=null;RemoteCarousel.refresh();check(controller.index==-1&&JamUI.calls==3);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true }); writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, `${upstream}NativeQueueList.java`, 'android/overlay/RemoteCarousel.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.CarouselHarness`], { encoding: 'utf8' }), /PASS/);
  const installer = readFileSync('android/overlay/RemoteCarouselInstaller.kt', 'utf8');
  assert.match(installer, /listOf\("Lrty;", "Lrtt;"\)/);
  assert.match(installer, /lookups.size == if \(type == "Lrty;"\) 1 else 2/);
  assert.match(installer, /invoke-virtual \{p0, v0, v0\}, Lrtm;->i\(II\)V/); // restore native current index
  assert.match(installer, /iput v1, v0, Lrty;->m:I/); // restore native cached counts
  assert.match(installer, /mutableClassDefBy\("Laixv;"\)\.interfaces.add/); // native lists are not java.util.List
  assert.match(readFileSync('android/overlay/RemoteCarousel.java', 'utf8'), /\(\(Items\) list\)\.get\(index\)/);
  assert.doesNotMatch(readFileSync('android/overlay/RemoteVolume.java', 'utf8'), /MotionEvent|dispatchTouchEvent|RemoteArtworkSwipe/);
  assert.doesNotMatch(readFileSync('android/overlay/RemoteCarousel.java', 'utf8'), /MotionEvent|dispatchTouchEvent|SKIP_NEXT|SKIP_PREVIOUS/);
});
