package com.gurukripa.photostudio;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.os.SystemClock;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class OverlayControlsInstrumentedTest {
    private File dir;
    private ActivityScenario<MainActivity> scenario;

    @Before public void setUp() throws Exception {
        DraftStore store = new DraftStore(InstrumentationRegistry.getInstrumentation().getTargetContext());
        dir = new File(store.root, "overlay-test-" + UUID.randomUUID());
        assertTrue(dir.mkdir());
        Bitmap image = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.BLUE);
        try (FileOutputStream out = new FileOutputStream(new File(dir, "original"))) {
            assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, out));
        } finally { image.recycle(); }
        store.save(dir, new JSONObject().put("design", "00017").put("status", "LOCAL ONLY"));
        scenario = ActivityScenario.launch(MainActivity.class);
        scenario.onActivity(activity -> {
            try {
                Method open = MainActivity.class.getDeclaredMethod("openDraft", File.class);
                open.setAccessible(true);
                open.invoke(activity, dir);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    @After public void tearDown() {
        if (scenario != null) scenario.close();
        if (dir != null) {
            new File(dir, "original").delete();
            new File(dir, "draft.json").delete();
            new File(dir, "draft.json.bak").delete();
            dir.delete();
        }
    }

    @Test public void textButtonOpensEditorAndAppliesText() {
        scenario.onActivity(activity -> {
            try {
                Button button = findButton(activity.getWindow().getDecorView(), "Text");
                assertNotNull(button); button.performClick();
                AlertDialog dialog = overlayDialog(activity);
                assertTrue(dialog.isShowing());
                EditText input = findInput(dialog.getWindow().getDecorView());
                assertNotNull(input); input.setText("Handmade jewellery");
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity -> {
            try {
                assertEquals("Handmade jewellery", state(activity).optString("caption"));
                assertEquals("text", editor(activity).active);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    @Test public void qrButtonOpensEditorAndEnablesQr() {
        scenario.onActivity(activity -> {
            try {
                Button button = findButton(activity.getWindow().getDecorView(), "QR");
                assertNotNull(button); button.performClick();
                AlertDialog dialog = overlayDialog(activity);
                assertTrue(dialog.isShowing());
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
            } catch (Exception e) { throw new RuntimeException(e); }
        });
        InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        scenario.onActivity(activity -> {
            try {
                assertTrue(state(activity).optBoolean("showQr"));
                assertEquals("00017_default", state(activity).optString("qrValue"));
                assertEquals("00017", state(activity).optString("qrDesign"));
                assertEquals("qr", editor(activity).active);
            } catch (Exception e) { throw new RuntimeException(e); }
        });
    }

    @Test public void verticalDragMovesPriceWithoutScrollingParent() {
        scenario.onActivity(activity -> {
            Bitmap original = Bitmap.createBitmap(400, 200, Bitmap.Config.ARGB_8888);
            Bitmap canvasBitmap = Bitmap.createBitmap(400, 300, Bitmap.Config.ARGB_8888);
            try {
                JSONObject data = new JSONObject().put("price", "₹ 1,250");
                RecordingScrollView scroll = new RecordingScrollView(activity);
                LinearLayout content = new LinearLayout(activity); content.setOrientation(LinearLayout.VERTICAL);
                EditorView editor = new EditorView(activity, original, data, null);
                content.addView(editor, new LinearLayout.LayoutParams(400, 300));
                content.addView(new View(activity), new LinearLayout.LayoutParams(400, 900));
                scroll.addView(content);
                int width = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY);
                int height = View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY);
                scroll.measure(width, height); scroll.layout(0, 0, 400, 300);
                editor.draw(new Canvas(canvasBitmap));
                long start = SystemClock.uptimeMillis();
                MotionEvent down = MotionEvent.obtain(start, start, MotionEvent.ACTION_DOWN, 200, 220, 0);
                MotionEvent move = MotionEvent.obtain(start, start + 50, MotionEvent.ACTION_MOVE, 200, 110, 0);
                MotionEvent up = MotionEvent.obtain(start, start + 100, MotionEvent.ACTION_UP, 200, 110, 0);
                try {
                    assertTrue(scroll.dispatchTouchEvent(down));
                    assertTrue("Editor should prevent parent interception while dragging", scroll.disallowed);
                    scroll.dispatchTouchEvent(move);
                    assertEquals("Page should not scroll during the drag", 0, scroll.getScrollY());
                    assertTrue("Price should move vertically", data.optDouble("priceY", 0.5) < 0.5);
                    scroll.dispatchTouchEvent(up);
                    assertFalse("Parent interception should be restored after the drag", scroll.disallowed);
                } finally { down.recycle(); move.recycle(); up.recycle(); }
            } catch (Exception e) { throw new RuntimeException(e); }
            finally { original.recycle(); canvasBitmap.recycle(); }
        });
    }

    private static final class RecordingScrollView extends ScrollView {
        boolean disallowed;
        RecordingScrollView(MainActivity context) { super(context); }
        @Override public void requestDisallowInterceptTouchEvent(boolean value) {
            disallowed = value;
            super.requestDisallowInterceptTouchEvent(value);
        }
    }
    private static AlertDialog overlayDialog(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("overlayEditorDialog"); field.setAccessible(true);
        AlertDialog dialog = (AlertDialog) field.get(activity); assertNotNull(dialog); return dialog;
    }
    private static JSONObject state(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("state"); field.setAccessible(true); return (JSONObject) field.get(activity);
    }
    private static EditorView editor(MainActivity activity) throws Exception {
        Field field = MainActivity.class.getDeclaredField("editor"); field.setAccessible(true); return (EditorView) field.get(activity);
    }
    private static Button findButton(View view, String text) {
        if (view instanceof Button && text.contentEquals(((Button) view).getText())) return (Button) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) { Button found = findButton(group.getChildAt(i), text); if (found != null) return found; }
        }
        return null;
    }
    private static EditText findInput(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) { EditText found = findInput(group.getChildAt(i)); if (found != null) return found; }
        }
        return null;
    }
}
