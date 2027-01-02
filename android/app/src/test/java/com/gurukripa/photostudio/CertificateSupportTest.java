package com.gurukripa.photostudio;

import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.cert.X509Certificate;
import static org.junit.Assert.*;

public class CertificateSupportTest {
    @Test public void originIsScopedByAddressAndPort() throws Exception {
        assertEquals(CertificateSupport.originKey("https://EXAMPLE.com/"),CertificateSupport.originKey("https://example.com:443"));
        assertNotEquals(CertificateSupport.originKey("https://example.com:443"),CertificateSupport.originKey("https://example.com:3847"));
        assertNotEquals(CertificateSupport.originKey("https://example.com:3847"),CertificateSupport.originKey("https://other.example:3847"));
    }
    @Test(expected=IllegalArgumentException.class) public void refusesHttpOrigin() throws Exception {CertificateSupport.origin("http://example.com");}
    @Test(expected=IllegalArgumentException.class) public void refusesPrivateKeyFile() throws Exception {CertificateSupport.parseCa("-----BEGIN PRIVATE KEY-----\nsecret\n-----END PRIVATE KEY-----".getBytes(StandardCharsets.US_ASCII));}
    @Test public void parsesPublicCaAndProducesFingerprint() throws Exception {
        try(InputStream in=getClass().getResourceAsStream("/fixture_ca.pem");ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            assertNotNull(in);byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1)out.write(buffer,0,n);
            X509Certificate certificate=CertificateSupport.parseCa(out.toByteArray());
            assertTrue(certificate.getBasicConstraints()>=0);
            assertEquals("D3:93:8F:D5:2F:55:5E:AE:44:EE:A9:1A:4F:E7:AA:F6:8E:75:5D:88:72:41:E0:A4:35:F7:12:0B:8A:FE:A3:80",CertificateSupport.fingerprint(certificate));
        }
    }
}
