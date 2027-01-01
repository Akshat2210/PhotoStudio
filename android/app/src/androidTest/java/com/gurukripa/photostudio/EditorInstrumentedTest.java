package com.gurukripa.photostudio;

import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.google.zxing.*;
import com.google.zxing.common.HybridBinarizer;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.concurrent.atomic.AtomicReference;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class EditorInstrumentedTest {
    @Test public void exportedPhotoContainsScannableQr() throws Exception {
        AtomicReference<Bitmap> image=new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{
            try {
                Bitmap source=Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888); source.eraseColor(Color.LTGRAY);
                JSONObject data=new JSONObject().put("design","00017").put("showQr",true).put("qrPrefix","ID:");
                EditorView view=new EditorView(InstrumentationRegistry.getInstrumentation().getTargetContext(),source,data,null);
                image.set(view.export());
            } catch(Exception e) { throw new RuntimeException(e); }
        });
        Bitmap imageBitmap=image.get(); Bitmap crop=Bitmap.createBitmap(imageBitmap,200,100,200,200);
        int[] pixels=new int[200*200]; crop.getPixels(pixels,0,200,0,0,200,200);
        String decoded=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(200,200,pixels)))).getText();
        assertEquals("ID:00017",decoded); crop.recycle(); imageBitmap.recycle();
    }
    @Test public void multilinePriceDrawsASecondLineInExport() throws Exception {
        AtomicReference<Bitmap> oneLine = new AtomicReference<>(), twoLines = new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try {
                Bitmap source = Bitmap.createBitmap(400, 400, Bitmap.Config.ARGB_8888);
                source.eraseColor(Color.BLUE);
                JSONObject data = new JSONObject().put("price", "22K").put("priceBg", Color.WHITE).put("priceAlpha", 255);
                EditorView view = new EditorView(InstrumentationRegistry.getInstrumentation().getTargetContext(), source, data, null);
                oneLine.set(view.export());
                data.put("price", "22K\n₹ 1,250");
                twoLines.set(view.export());
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        try {
            assertEquals("Single-line tag does not reach second line", Color.BLUE, oneLine.get().getPixel(200, 230));
            assertNotEquals("Two-line tag draws a background for its second line", Color.BLUE, twoLines.get().getPixel(200, 230));
        } finally { oneLine.get().recycle(); twoLines.get().recycle(); }
    }
    @Test public void editableQrUsesItsOwnValueInsteadOfDesignId() throws Exception {
        AtomicReference<Bitmap> image=new AtomicReference<>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(()->{try {
            Bitmap source=Bitmap.createBitmap(600,400,Bitmap.Config.ARGB_8888);source.eraseColor(Color.LTGRAY);
            JSONObject data=new JSONObject().put("design","00017").put("showQr",true).put("qrPrefix","ID:").put("qrValue","ID:custom-42").put("qrDesign","00017");
            image.set(new EditorView(InstrumentationRegistry.getInstrumentation().getTargetContext(),source,data,null).export());
        } catch(Exception e) {throw new RuntimeException(e);} });
        Bitmap full=image.get();Bitmap crop=Bitmap.createBitmap(full,200,100,200,200);
        try {int[] pixels=new int[200*200];crop.getPixels(pixels,0,200,0,0,200,200);
            String decoded=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(200,200,pixels)))).getText();
            assertEquals("ID:custom-42",decoded);
        } finally {crop.recycle();full.recycle();}
    }
    @Test public void launchesHomeAndServerSetup() {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->{
                Button settings=findButton(activity.getWindow().getDecorView(),"Server setup");
                assertNotNull(settings); settings.performClick();
                assertNotNull(findButton(activity.getWindow().getDecorView(),"Test saved connection"));
            });
        }
    }
    @Test public void editorRotationUndoRedoAndDraftPersist() throws Exception {
        DraftStore store=new DraftStore(InstrumentationRegistry.getInstrumentation().getTargetContext());
        File dir=new File(store.root,"editor-test-"+UUID.randomUUID()); assertTrue(dir.mkdir());
        Bitmap image=Bitmap.createBitmap(40,20,Bitmap.Config.ARGB_8888); image.eraseColor(Color.BLUE);
        try {
            try(FileOutputStream out=new FileOutputStream(new File(dir,"original"))) { assertTrue(image.compress(Bitmap.CompressFormat.JPEG,90,out)); }
            store.save(dir,new JSONObject().put("design","00017").put("status","LOCAL ONLY"));
            try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
                scenario.onActivity(activity->{
                    try {
                        Method open=MainActivity.class.getDeclaredMethod("openDraft",File.class); open.setAccessible(true); open.invoke(activity,dir);
                        Field current=MainActivity.class.getDeclaredField("state"); current.setAccessible(true);
                        Button rotate=findButton(activity.getWindow().getDecorView(),"Rotate"); assertNotNull(rotate); rotate.performClick();
                        assertEquals(90,((JSONObject)current.get(activity)).optInt("rotation"));
                        findButton(activity.getWindow().getDecorView(),"Undo").performClick();
                        assertEquals(0,((JSONObject)current.get(activity)).optInt("rotation"));
                        findButton(activity.getWindow().getDecorView(),"Redo").performClick();
                        assertEquals(90,((JSONObject)current.get(activity)).optInt("rotation"));
                    } catch(Exception e) { throw new RuntimeException(e); }
                });
            }
            assertEquals(90,new DraftStore(InstrumentationRegistry.getInstrumentation().getTargetContext()).load(dir).optInt("rotation"));
        } finally {
            image.recycle(); new File(dir,"original").delete(); new File(dir,"draft.json").delete(); new File(dir,"draft.json.bak").delete(); dir.delete();
        }
    }
    private Button findButton(View view,String text) {
        if(view instanceof Button && text.contentEquals(((Button)view).getText())) return (Button)view;
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view; for(int i=0;i<group.getChildCount();i++) { Button result=findButton(group.getChildAt(i),text); if(result!=null)return result; }
        }
        return null;
    }
}
