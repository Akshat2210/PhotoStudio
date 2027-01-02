package com.gurukripa.photostudio;

import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.MessageDigest;
import java.security.Signature;
import java.util.Base64;

/** Builds a PKCS#10 request; only the public key and a signature leave the device. */
final class DeviceRequest {
    private DeviceRequest() { }
    private static byte[] tagged(int tag,byte[] body) {
        ByteArrayOutputStream out=new ByteArrayOutputStream();out.write(tag);
        int length=body.length;if(length<128)out.write(length);else {int bytes=0;for(int n=length;n>0;n>>>=8)bytes++;out.write(0x80|bytes);for(int i=bytes-1;i>=0;i--)out.write((length>>>(i*8))&255);}
        out.write(body,0,body.length);return out.toByteArray();
    }
    private static byte[] join(byte[]... values) {ByteArrayOutputStream out=new ByteArrayOutputStream();for(byte[] value:values)out.write(value,0,value.length);return out.toByteArray();}
    private static byte[] seq(byte[]... values){return tagged(0x30,join(values));}
    static byte[] create(KeyPair pair) throws Exception {
        byte[] cnOid=new byte[]{0x06,0x03,0x55,0x04,0x03};
        byte[] subject=seq(tagged(0x31,seq(cnOid,tagged(0x0c,"Gurukripa Photo Device".getBytes(StandardCharsets.UTF_8)))));
        byte[] info=seq(new byte[]{0x02,0x01,0x00},subject,pair.getPublic().getEncoded(),new byte[]{(byte)0xa0,0x00});
        Signature signer=Signature.getInstance("SHA256withECDSA");signer.initSign(pair.getPrivate());signer.update(info);
        byte[] algorithm=seq(new byte[]{0x06,0x08,0x2a,(byte)0x86,0x48,(byte)0xce,0x3d,0x04,0x03,0x02});
        byte[] request=seq(info,algorithm,tagged(0x03,join(new byte[]{0x00},signer.sign())));
        String encoded=Base64.getMimeEncoder(64,new byte[]{'\n'}).encodeToString(request);
        return ("-----BEGIN CERTIFICATE REQUEST-----\n"+encoded+"\n-----END CERTIFICATE REQUEST-----\n").getBytes(StandardCharsets.US_ASCII);
    }
    static String publicKeyFingerprint(KeyPair pair) throws Exception {
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(pair.getPublic().getEncoded());
        String raw=CertificateSupport.hex(digest);StringBuilder out=new StringBuilder();for(int i=0;i<raw.length();i+=2){if(i>0)out.append(':');out.append(raw,i,i+2);}return out.toString();
    }
}
