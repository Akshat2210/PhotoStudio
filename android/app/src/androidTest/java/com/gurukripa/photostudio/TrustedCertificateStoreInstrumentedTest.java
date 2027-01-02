package com.gurukripa.photostudio;

import android.content.Context;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.security.cert.X509Certificate;
import java.util.UUID;
import static org.junit.Assert.*;

@RunWith(AndroidJUnit4.class)
public class TrustedCertificateStoreInstrumentedTest {
    @Test public void importedCertificateOnlyAppliesToItsOrigin() throws Exception {
        Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        TrustedCertificateStore store=new TrustedCertificateStore(context);
        String host=UUID.randomUUID()+".example.test", first="https://"+host+":3847", otherPort="https://"+host+":3848", otherHost="https://other-"+host+":3847";
        try(InputStream in=context.getResources().openRawResource(R.raw.gurukripa_photo_ca);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1)out.write(b,0,n);X509Certificate cert=CertificateSupport.parseCa(out.toByteArray());
            try {store.save(first,cert);assertNotNull(store.socketFactory(first));assertNull(store.socketFactory(otherPort));assertNull(store.socketFactory(otherHost));}
            finally {store.remove(first);store.remove(otherPort);store.remove(otherHost);}
        }
    }
}
