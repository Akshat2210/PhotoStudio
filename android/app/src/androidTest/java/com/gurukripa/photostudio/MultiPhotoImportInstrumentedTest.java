package com.gurukripa.photostudio;

import android.app.Activity;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.view.MotionEvent;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class MultiPhotoImportInstrumentedTest {
    @Test public void importsSelectionAndKeepsDetailsSeparateWhenNavigatingAndReopening() throws Exception {
        File cache=InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir();
        File first=new File(cache,"batch-test-"+UUID.randomUUID()+".jpg"), second=new File(cache,"batch-test-"+UUID.randomUUID()+".jpg");
        Bitmap image=Bitmap.createBitmap(20,20,Bitmap.Config.ARGB_8888);
        for(File file:new File[]{first,second}) try(FileOutputStream out=new FileOutputStream(file)) { assertTrue(image.compress(Bitmap.CompressFormat.JPEG,90,out)); }
        image.recycle();
        AtomicReference<ArrayList<File>> imported=new AtomicReference<>();
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->{ try {
                Intent result=new Intent(); ClipData clips=ClipData.newRawUri("photos",Uri.fromFile(first)); clips.addItem(new ClipData.Item(Uri.fromFile(second))); result.setClipData(clips);
                Method callback=MainActivity.class.getDeclaredMethod("onActivityResult",int.class,int.class,Intent.class); callback.setAccessible(true); callback.invoke(activity,1,Activity.RESULT_OK,result);
            } catch(Exception e) { throw new RuntimeException(e); } });
            long deadline=System.currentTimeMillis()+15000;
            while(imported.get()==null && System.currentTimeMillis()<deadline) {
                scenario.onActivity(activity->{try {Field f=MainActivity.class.getDeclaredField("draftBatch"); f.setAccessible(true); ArrayList<File> batch=(ArrayList<File>)f.get(activity); if(batch.size()==2)imported.set(new ArrayList<>(batch));}catch(Exception e){throw new RuntimeException(e);}});
                if(imported.get()==null)Thread.sleep(100);
            }
            assertNotNull("Both images should become a navigable group",imported.get());
            scenario.onActivity(activity->{try {
                Field field=MainActivity.class.getDeclaredField("designField"); field.setAccessible(true); ((EditText)field.get(activity)).setText("00017");
                Button next=findButton(activity.getWindow().getDecorView(),"Next photo"); assertNotNull(next); next.performClick();
                assertEquals("",((EditText)field.get(activity)).getText().toString());
                ((EditText)field.get(activity)).setText("00018");
                View swipe=findDescription(activity.getWindow().getDecorView(),"Swipe left or right to change photo"); assertNotNull(swipe);
                long now=SystemClock.uptimeMillis();
                MotionEvent down=MotionEvent.obtain(now,now,MotionEvent.ACTION_DOWN,20,20,0);
                MotionEvent up=MotionEvent.obtain(now,now+300,MotionEvent.ACTION_UP,300,20,0);
                swipe.dispatchTouchEvent(down); swipe.dispatchTouchEvent(up); down.recycle(); up.recycle();
                assertEquals("00017",((EditText)field.get(activity)).getText().toString());
            } catch(Exception e) { throw new RuntimeException(e); }});
            scenario.recreate();
            scenario.onActivity(activity->{try {
                Method open=MainActivity.class.getDeclaredMethod("openDraft",File.class); open.setAccessible(true); open.invoke(activity,imported.get().get(0));
                assertNotNull(findButton(activity.getWindow().getDecorView(),"Next photo"));
                findButton(activity.getWindow().getDecorView(),"Next photo").performClick();
                Field field=MainActivity.class.getDeclaredField("designField"); field.setAccessible(true);
                assertEquals("00018",((EditText)field.get(activity)).getText().toString());
            } catch(Exception e) { throw new RuntimeException(e); }});
        } finally {
            first.delete(); second.delete();
            if(imported.get()!=null)for(File dir:imported.get()) { new File(dir,"original").delete(); new File(dir,"draft.json").delete(); new File(dir,"draft.json.bak").delete(); dir.delete(); }
        }
    }
    private Button findButton(View view,String text) {
        if(view instanceof Button && text.contentEquals(((Button)view).getText()))return (Button)view;
        if(view instanceof ViewGroup) { ViewGroup group=(ViewGroup)view; for(int i=0;i<group.getChildCount();i++){Button found=findButton(group.getChildAt(i),text);if(found!=null)return found;} }
        return null;
    }
    private View findDescription(View view,String description) {
        if(description.contentEquals(view.getContentDescription()==null?"":view.getContentDescription()))return view;
        if(view instanceof ViewGroup) { ViewGroup group=(ViewGroup)view; for(int i=0;i<group.getChildCount();i++){View found=findDescription(group.getChildAt(i),description);if(found!=null)return found;} }
        return null;
    }
}
