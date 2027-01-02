package com.gurukripa.photostudio;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyStore;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class DeviceIdentityInstrumentedTest {
    @Test public void deviceKeyStaysInKeystoreAndIsScopedToServerOrigin() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();DeviceIdentityStore store=new DeviceIdentityStore(context);
        String origin="https://"+UUID.randomUUID()+".example.test:3847",other="https://"+UUID.randomUUID()+".example.test:3847";
        try {
            KeyPair first=store.keyPair(origin,true),same=store.keyPair(origin,false),second=store.keyPair(other,true);
            assertNull(first.getPrivate().getEncoded());assertArrayEquals(first.getPublic().getEncoded(),same.getPublic().getEncoded());
            assertNotEquals(DeviceRequest.publicKeyFingerprint(first),DeviceRequest.publicKeyFingerprint(second));
            String request=new String(DeviceRequest.create(first),StandardCharsets.US_ASCII);assertTrue(request.contains("CERTIFICATE REQUEST"));assertFalse(request.contains("PRIVATE KEY"));
        } finally {
            KeyStore keystore=KeyStore.getInstance("AndroidKeyStore");keystore.load(null);
            keystore.deleteEntry("photo-device-"+CertificateSupport.originKey(origin));keystore.deleteEntry("photo-device-"+CertificateSupport.originKey(other));
        }
    }
}
