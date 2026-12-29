package com.gurukripa.photostudio;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class SecureSettingsInstrumentedTest {
    @Test public void tokenRoundTripsThroughKeystore() throws Exception {
        SecureSettings settings=new SecureSettings(InstrumentationRegistry.getInstrumentation().getTargetContext());
        String token="test-token-0123456789-abcdefghijklmnopqrstuvwxyz";
        settings.save("HTTPS://example.test:3847/",token);
        assertEquals("https://example.test:3847",settings.url());
        assertEquals(token,settings.token());
    }
    @Test public void rejectsUnencryptedAndCredentialUrls() throws Exception {
        SecureSettings settings=new SecureSettings(InstrumentationRegistry.getInstrumentation().getTargetContext());
        try { settings.save("http://example.test","test-token-0123456789-abcdefghijklmnopqrstuvwxyz"); fail("HTTP must not be accepted"); }
        catch(IllegalArgumentException expected) { }
        try { settings.save("https://user:pass@example.test","test-token-0123456789-abcdefghijklmnopqrstuvwxyz"); fail("Credentials in URL must not be accepted"); }
        catch(IllegalArgumentException expected) { }
    }
}
