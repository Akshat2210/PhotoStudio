package com.gurukripa.photostudio;

import android.content.Context;
import android.graphics.Bitmap;
import android.net.Uri;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class DraftStoreInstrumentedTest {
    @Test public void draftAndEditsSurviveNewStoreInstance() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        DraftStore first=new DraftStore(context);
        File dir=new File(first.root,"test-"+UUID.randomUUID()); assertTrue(dir.mkdir());
        try {
            JSONObject data=new JSONObject().put("design","00017").put("price","₹ 1200").put("status","UNCERTAIN — check gallery before retry");
            first.save(dir,data);
            JSONObject restored=new DraftStore(context).load(dir);
            assertEquals("00017",restored.getString("design")); assertEquals("₹ 1200",restored.getString("price"));
            assertTrue(restored.getString("status").startsWith("UNCERTAIN"));
        } finally { new File(dir,"draft.json").delete(); new File(dir,"draft.json.bak").delete(); dir.delete(); }
    }
    @Test public void jpegExportProducesUploadableData() throws Exception {
        Bitmap photo=Bitmap.createBitmap(100,80,Bitmap.Config.ARGB_8888);
        try { byte[] bytes=DraftStore.jpeg(photo); assertTrue(bytes.length>0); assertTrue(bytes.length<=12*1024*1024); }
        finally { photo.recycle(); }
    }
    @Test public void pendingSaveAndExactImageSurviveStoreRecreation() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext(); DraftStore first=new DraftStore(context);
        File dir=new File(first.root,"pending-test-"+UUID.randomUUID()); assertTrue(dir.mkdir()); String operation=UUID.randomUUID().toString();
        byte[] edited=new byte[]{1,2,3,4};
        try {
            first.savePendingImage(dir,operation,edited);
            first.save(dir,new JSONObject().put("projectPending",operation).put("projectPendingData",new JSONObject().put("revision",1).put("design","00017")));
            DraftStore restored=new DraftStore(context);
            assertArrayEquals(edited,restored.loadPendingImage(dir,operation));
            assertEquals(operation,restored.load(dir).getString("projectPending"));
            assertEquals("00017",restored.load(dir).getJSONObject("projectPendingData").getString("design"));
            restored.removePendingImage(dir,operation);
        } finally {
            first.removePendingImage(dir,operation); new File(dir,"draft.json").delete(); new File(dir,"draft.json.bak").delete(); dir.delete();
        }
    }
}
