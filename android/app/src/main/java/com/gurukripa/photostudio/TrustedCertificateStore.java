package com.gurukripa.photostudio;

import android.content.Context;
import android.util.AtomicFile;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import javax.net.ssl.KeyManager;

final class TrustedCertificateStore {
    private final File root;
    private final Context context;
    TrustedCertificateStore(Context context) {this.context=context.getApplicationContext();root=new File(context.getFilesDir(),"server-certificates");}
    private AtomicFile file(String origin) throws Exception {return new AtomicFile(new File(root,CertificateSupport.originKey(origin)+".der"));}
    boolean hasStored(String origin) throws Exception {return file(origin).getBaseFile().exists();}
    void save(String origin,X509Certificate certificate) throws Exception {
        CertificateSupport.origin(origin); CertificateSupport.parseCa(certificate.getEncoded());
        if(!root.exists()&&!root.mkdirs())throw new IllegalStateException("Cannot create certificate storage.");
        AtomicFile file=file(origin);FileOutputStream out=null;
        try{out=file.startWrite();out.write(certificate.getEncoded());file.finishWrite(out);}catch(Exception e){if(out!=null)file.failWrite(out);throw e;}
    }
    X509Certificate load(String origin) throws Exception {
        AtomicFile file=file(origin);
        try(FileInputStream in=file.openRead();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] bytes=new byte[4096];int n;while((n=in.read(bytes))!=-1){if(out.size()+n>64*1024)throw new IllegalStateException("Stored certificate is too large.");out.write(bytes,0,n);}return CertificateSupport.parseCa(out.toByteArray());
        } catch(java.io.FileNotFoundException e) {return null;}
    }
    void remove(String origin) throws Exception {file(origin).delete();}
    SSLSocketFactory socketFactory(String origin) throws Exception {
        return socketFactory(origin,null);
    }
    SSLSocketFactory socketFactory(String origin,KeyManager[] clientKeys) throws Exception {
        X509Certificate cert=load(origin);
        if(cert==null && "192.168.1.18".equals(new java.net.URI(CertificateSupport.origin(origin)).getHost())) {
            try(java.io.InputStream in=context.getResources().openRawResource(R.raw.gurukripa_photo_ca);ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                byte[] b=new byte[4096];int n;while((n=in.read(b))!=-1){if(out.size()+n>64*1024)throw new IllegalStateException("Bundled CA is too large.");out.write(b,0,n);}cert=CertificateSupport.parseCa(out.toByteArray());
            }
        }
        if(cert==null && clientKeys==null)return null;
        TrustManagerFactory managers=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        if(cert==null)managers.init((KeyStore)null);else {KeyStore keys=KeyStore.getInstance(KeyStore.getDefaultType());keys.load(null);keys.setCertificateEntry("server-ca",cert);managers.init(keys);}
        SSLContext tls=SSLContext.getInstance("TLS");tls.init(clientKeys,managers.getTrustManagers(),null);return tls.getSocketFactory();
    }
}
