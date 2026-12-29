package com.gurukripa.photostudio;

import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.view.View;
import android.view.ViewGroup;
import android.view.KeyEvent;
import android.text.InputType;
import android.widget.EditText;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.json.JSONObject;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class PriceButtonInstrumentedTest {
    @Test public void tappingPriceOpensEditorAndAppliesValue() throws Exception {
        DraftStore store = new DraftStore(InstrumentationRegistry.getInstrumentation().getTargetContext());
        File dir = new File(store.root, "price-test-" + UUID.randomUUID());
        assertTrue(dir.mkdir());
        Bitmap image = Bitmap.createBitmap(40, 20, Bitmap.Config.ARGB_8888);
        image.eraseColor(Color.BLUE);
        try {
            try (FileOutputStream out = new FileOutputStream(new File(dir, "original"))) {
                assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, out));
            }
            store.save(dir, new JSONObject().put("status", "LOCAL ONLY"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                scenario.onActivity(activity -> {
                    try {
                        Method open = MainActivity.class.getDeclaredMethod("openDraft", File.class);
                        open.setAccessible(true);
                        open.invoke(activity, dir);
                        android.view.View price = findText(activity.getWindow().getDecorView(), "Price");
                        assertNotNull(price);
                        price.performClick();
                        Field dialogField = MainActivity.class.getDeclaredField("priceEditorDialog");
                        dialogField.setAccessible(true);
                        AlertDialog dialog = (AlertDialog) dialogField.get(activity);
                        assertNotNull("Price dialog should be created", dialog);
                        assertTrue("Price dialog should be shown", dialog.isShowing());
                        EditText input = findInput(dialog.getWindow().getDecorView());
                        assertNotNull("Price input should be available", input);
                        assertTrue((input.getInputType() & InputType.TYPE_TEXT_FLAG_MULTI_LINE) != 0);
                        input.setText("22K");
                        input.requestFocus();
                        input.setSelection(input.length());
                        input.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER));
                        input.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER));
                        assertEquals("22K\n", input.getText().toString());
                        input.getText().append("₹ 1,250");
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick();
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.onActivity(activity -> {
                    try {
                        Field state = MainActivity.class.getDeclaredField("state"); state.setAccessible(true);
                        assertEquals("22K\n₹ 1,250", ((JSONObject) state.get(activity)).optString("price"));
                    } catch (Exception e) { throw new RuntimeException(e); }
                });
            }
        } finally {
            image.recycle();
            new File(dir, "original").delete();
            new File(dir, "draft.json").delete();
            new File(dir, "draft.json.bak").delete();
            dir.delete();
        }
    }
    private static android.view.View findText(android.view.View view, String value) {
        if (view instanceof android.widget.Button && value.contentEquals(((android.widget.Button) view).getText())) return view;
        if (view instanceof android.view.ViewGroup) {
            android.view.ViewGroup group = (android.view.ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.view.View match = findText(group.getChildAt(i), value);
                if (match != null) return match;
            }
        }
        return null;
    }
    private static EditText findInput(View view) {
        if (view instanceof EditText) return (EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                EditText result = findInput(group.getChildAt(i));
                if (result != null) return result;
            }
        }
        return null;
    }
}
