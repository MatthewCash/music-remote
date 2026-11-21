import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { mkdirSync, writeFileSync } from 'node:fs';

test('pending selection shows one loading indicator per native play control and restores Local controls', () => {
  const root = 'build/test/selection-loading', pkg = 'app/morphe/extension/music/patches/jam';
  const sources = {
    'android/content/Context.java': 'package android.content;public class Context {}',
    'android/content/res/Resources.java': `package android.content.res;public class Resources {
      public static class NotFoundException extends RuntimeException{}public String name;public String getResourceEntryName(int id){if(name==null)throw new NotFoundException();return name;}
    }`,
    'android/view/Gravity.java': 'package android.view;public class Gravity {public static int TOP=1,LEFT=2;}',
    'android/view/View.java': `package android.view;public class View {
      public static int IMPORTANT_FOR_ACCESSIBILITY_NO=2;public float alpha=1;public Object params;
      public android.content.res.Resources resources=new android.content.res.Resources();
      public int getId(){return 1;}public android.content.res.Resources getResources(){return resources;}
      public android.content.Context getContext(){return new android.content.Context();}public boolean isShown(){return true;}
      public int getWidth(){return 100;}public int getHeight(){return 100;}public void getLocationOnScreen(int[] a){a[0]=20;a[1]=30;}
      public float getAlpha(){return alpha;}public void setAlpha(float v){alpha=v;}public void setLayoutParams(Object p){params=p;}
      public void setClickable(boolean v){}public void setImportantForAccessibility(int v){}
    }`,
    'android/view/ViewGroup.java': `package android.view;public class ViewGroup extends View {
      public java.util.List<View> children=new java.util.ArrayList<>();public int getChildCount(){return children.size();}
      public View getChildAt(int i){return children.get(i);}public void addView(View v){children.add(v);}public void removeView(View v){children.remove(v);}
    }`,
    'android/widget/FrameLayout.java': `package android.widget;public class FrameLayout extends android.view.ViewGroup {
      public static class LayoutParams {public int leftMargin,topMargin;public LayoutParams(int w,int h,int gravity){}}
    }`,
    'android/widget/ProgressBar.java': 'package android.widget;public class ProgressBar extends android.view.View {public ProgressBar(android.content.Context c){}public void setIndeterminate(boolean b){}}',
    [`${pkg}/LoadingHarness.java`]: `package app.morphe.extension.music.patches.jam;import android.widget.*;import android.view.*;
      public class LoadingHarness {
        static void check(boolean v){if(!v)throw new AssertionError();}public static void main(String[] args){
          FrameLayout decor=new FrameLayout();View full=new View(),mini=new View();full.resources.name="player_control_play_pause_replay_button";
          mini.resources.name="mini_player_play_pause_replay_button";mini.alpha=.8f;decor.addView(full);decor.addView(mini);
          RemoteSelectionLoading.render(decor,true);check(decor.getChildCount()==4&&full.alpha==0&&mini.alpha==0);
          RemoteSelectionLoading.render(decor,true);check(decor.getChildCount()==4); // repeated snapshots never duplicate indicators
          RemoteSelectionLoading.render(decor,false);check(decor.getChildCount()==2&&full.alpha==1&&mini.alpha==.8f);
          RemoteSelectionLoading.render(decor,true);RemoteSelectionLoading.render(decor,false);check(decor.getChildCount()==2);
          System.out.println("PASS");
        }
      }`,
  };
  const paths = [];
  for (const [name, content] of Object.entries(sources)) {
    const path = `${root}/${name}`; mkdirSync(path.slice(0, path.lastIndexOf('/')), { recursive: true }); writeFileSync(path, content); paths.push(path);
  }
  execFileSync('javac', ['-d', root, ...paths, 'android/overlay/RemoteSelectionLoading.java']);
  assert.match(execFileSync('java', ['-cp', root, `${pkg.replaceAll('/', '.')}.LoadingHarness`], { encoding: 'utf8' }), /PASS/);
});
