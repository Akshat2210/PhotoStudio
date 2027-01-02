package com.gurukripa.photostudio;

import java.io.ByteArrayInputStream;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Collection;
import java.util.Locale;

final class CertificateSupport {
    private CertificateSupport() { }
    static String origin(String value) throws Exception {
        URI uri=new URI(value);
        if(!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost()==null || uri.getUserInfo()!=null || uri.getQuery()!=null || uri.getFragment()!=null || uri.getPort()>65535 || (uri.getPath()!=null && !uri.getPath().isEmpty() && !"/".equals(uri.getPath())))
            throw new IllegalArgumentException("Save a valid HTTPS server address first.");
        int port=uri.getPort()<0?443:uri.getPort();
        return new URI("https",null,uri.getHost().toLowerCase(Locale.ROOT),port,null,null,null).toString();
    }
    static String hex(byte[] bytes) {
        StringBuilder result=new StringBuilder();for(byte b:bytes)result.append(String.format(Locale.ROOT,"%02X",b & 0xff));return result.toString();
    }
    static String originKey(String value) throws Exception {
        return hex(MessageDigest.getInstance("SHA-256").digest(origin(value).getBytes(StandardCharsets.UTF_8))).toLowerCase(Locale.ROOT);
    }
    static X509Certificate parseCa(byte[] bytes) throws Exception {
        if(bytes==null || bytes.length==0 || bytes.length>64*1024)throw new IllegalArgumentException("Choose one CA certificate under 64 KiB.");
        String text=new String(bytes,StandardCharsets.ISO_8859_1);
        if(text.contains("PRIVATE KEY"))throw new IllegalArgumentException("This file contains a private key. Choose only the public CA certificate.");
        Collection<? extends Certificate> certs=CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(bytes));
        if(certs.size()!=1 || !(certs.iterator().next() instanceof X509Certificate))throw new IllegalArgumentException("Choose exactly one X.509 CA certificate.");
        X509Certificate cert=(X509Certificate)certs.iterator().next();cert.checkValidity();
        boolean[] usage=cert.getKeyUsage();
        if(cert.getBasicConstraints()<0 || (usage!=null && (usage.length<=5 || !usage[5])))throw new IllegalArgumentException("Choose a CA certificate capable of signing certificates.");
        return cert;
    }
    static String fingerprint(X509Certificate cert) throws Exception {
        String raw=hex(MessageDigest.getInstance("SHA-256").digest(cert.getEncoded()));StringBuilder formatted=new StringBuilder();
        for(int i=0;i<raw.length();i+=2){if(i>0)formatted.append(':');formatted.append(raw,i,i+2);}return formatted.toString();
    }
}
