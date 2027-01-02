package com.gurukripa.photostudio;

import org.junit.Test;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.spec.ECGenParameterSpec;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.*;

public class DeviceRequestTest {
    @Test public void generatedRequestHasValidSignatureAndNoPrivateKey() throws Exception {
        KeyPairGenerator generator=KeyPairGenerator.getInstance("EC");generator.initialize(new ECGenParameterSpec("secp256r1"));KeyPair pair=generator.generateKeyPair();
        byte[] csr=DeviceRequest.create(pair);String pem=new String(csr,java.nio.charset.StandardCharsets.US_ASCII);
        assertTrue(pem.contains("BEGIN CERTIFICATE REQUEST"));assertFalse(pem.contains("PRIVATE KEY"));assertEquals(95,DeviceRequest.publicKeyFingerprint(pair).length());
        Path openssl=Path.of("C:/Program Files/Git/usr/bin/openssl.exe");
        if(Files.exists(openssl)) {Path file=Files.createTempFile("photo-device-request-", ".pem");try {
            Files.write(file,csr);Process process=new ProcessBuilder(openssl.toString(),"req","-in",file.toString(),"-verify","-noout").redirectErrorStream(true).start();
            assertTrue("OpenSSL request verification timed out",process.waitFor(15,TimeUnit.SECONDS));assertEquals(0,process.exitValue());
            Process publicKey=new ProcessBuilder(openssl.toString(),"req","-in",file.toString(),"-pubkey","-noout").start();
            byte[] output=publicKey.getInputStream().readAllBytes();assertTrue(publicKey.waitFor(15,TimeUnit.SECONDS));assertEquals(0,publicKey.exitValue());
            String text=new String(output,java.nio.charset.StandardCharsets.US_ASCII).replace("-----BEGIN PUBLIC KEY-----","").replace("-----END PUBLIC KEY-----","").replaceAll("\\s","");
            assertArrayEquals(pair.getPublic().getEncoded(),java.util.Base64.getDecoder().decode(text));
            Process details=new ProcessBuilder(openssl.toString(),"req","-in",file.toString(),"-text","-noout").start();
            String info=new String(details.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertTrue(details.waitFor(15,TimeUnit.SECONDS));assertEquals(0,details.exitValue());assertTrue(info.contains("id-ecPublicKey"));assertTrue(info.contains("prime256v1"));
        } finally {Files.deleteIfExists(file);} }
    }
}
