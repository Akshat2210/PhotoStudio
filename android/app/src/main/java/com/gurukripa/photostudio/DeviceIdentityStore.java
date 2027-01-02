package com.gurukripa.photostudio;

import android.content.Context;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.AtomicFile;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.Principal;
import java.security.PrivateKey;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.security.spec.ECGenParameterSpec;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import javax.net.ssl.KeyManager;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

final class DeviceIdentityStore {
    private final File root;
    DeviceIdentityStore(Context context) {root=new File(context.getFilesDir(),"device-identities");}
    private String alias(String origin) throws Exception {return "photo-device-"+CertificateSupport.originKey(origin);}
    private AtomicFile chainFile(String origin) throws Exception {return new AtomicFile(new File(root,CertificateSupport.originKey(origin)+".pem"));}
    private KeyStore keyStore() throws Exception {KeyStore store=KeyStore.getInstance("AndroidKeyStore");store.load(null);return store;}
    KeyPair keyPair(String origin,boolean create) throws Exception {
        String alias=alias(origin);KeyStore store=keyStore();
        if(!store.containsAlias(alias)) {
            if(!create)throw new IllegalStateException("Create and register a device request first.");
            KeyPairGenerator generator=KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC,"AndroidKeyStore");
            generator.initialize(new KeyGenParameterSpec.Builder(alias,KeyProperties.PURPOSE_SIGN | KeyProperties.PURPOSE_VERIFY)
                .setAlgorithmParameterSpec(new ECGenParameterSpec("secp256r1")).setDigests(KeyProperties.DIGEST_SHA256).build());
            generator.generateKeyPair();store=keyStore();
        }
        return new KeyPair(store.getCertificate(alias).getPublicKey(),(PrivateKey)store.getKey(alias,null));
    }
    private X509Certificate[] validateChain(String origin,byte[] bytes) throws Exception {
        if(bytes==null || bytes.length==0 || bytes.length>64*1024)throw new IllegalArgumentException("Choose a device certificate bundle under 64 KiB.");
        if(new String(bytes,StandardCharsets.ISO_8859_1).contains("PRIVATE KEY"))throw new IllegalArgumentException("The device certificate file must not contain a private key.");
        Collection<? extends Certificate> parsed=CertificateFactory.getInstance("X.509").generateCertificates(new ByteArrayInputStream(bytes));
        if(parsed.size()!=2)throw new IllegalArgumentException("Choose the device certificate bundle created by the desktop manager.");
        List<X509Certificate> certs=new ArrayList<>();for(Certificate cert:parsed){if(!(cert instanceof X509Certificate))throw new IllegalArgumentException("Invalid device certificate.");certs.add((X509Certificate)cert);}
        X509Certificate leaf=certs.get(0),ca=certs.get(1); leaf.checkValidity();ca.checkValidity();
        if(leaf.getBasicConstraints()>=0 || ca.getBasicConstraints()<0)throw new IllegalArgumentException("Invalid device certificate chain.");
        boolean[] usage=leaf.getKeyUsage();List<String> purposes=leaf.getExtendedKeyUsage();
        if(usage==null || usage.length==0 || !usage[0] || purposes==null || !purposes.contains("1.3.6.1.5.5.7.3.2"))throw new IllegalArgumentException("Certificate is not valid for device authentication.");
        if(!leaf.getIssuerX500Principal().equals(ca.getSubjectX500Principal()))throw new IllegalArgumentException("Certificate issuer does not match the device CA.");
        leaf.verify(ca.getPublicKey());ca.verify(ca.getPublicKey());
        if(!Arrays.equals(leaf.getPublicKey().getEncoded(),keyPair(origin,false).getPublic().getEncoded()))throw new IllegalArgumentException("This certificate belongs to a different phone or server address.");
        return new X509Certificate[]{leaf,ca};
    }
    void importChain(String origin,byte[] bytes) throws Exception {
        validateChain(origin,bytes);if(!root.exists()&&!root.mkdirs())throw new IllegalStateException("Cannot create identity storage.");
        AtomicFile file=chainFile(origin);FileOutputStream out=null;try{out=file.startWrite();out.write(bytes);file.finishWrite(out);}catch(Exception e){if(out!=null)file.failWrite(out);throw e;}
    }
    X509Certificate[] chain(String origin) throws Exception {
        try(FileInputStream in=chainFile(origin).openRead();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>64*1024)throw new IllegalStateException("Device certificate is too large.");out.write(buffer,0,n);}return validateChain(origin,out.toByteArray());
        } catch(java.io.FileNotFoundException e){throw new IllegalStateException("Import this phone's approved device certificate first.");}
    }
    KeyManager[] keyManagers(String origin) throws Exception {
        final X509Certificate[] chain=chain(origin);final PrivateKey key=keyPair(origin,false).getPrivate();final String alias=alias(origin);
        return new KeyManager[]{new X509ExtendedKeyManager() {
            private boolean supports(String[] types,Principal[] issuers) {
                boolean type=false;if(types!=null)for(String value:types)if(value!=null && value.toUpperCase(java.util.Locale.ROOT).startsWith("EC"))type=true;
                if(!type)return false;if(issuers==null || issuers.length==0)return true;
                for(Principal issuer:issuers)if(chain[1].getSubjectX500Principal().equals(issuer) || chain[0].getIssuerX500Principal().equals(issuer))return true;return false;
            }
            @Override public String[] getClientAliases(String type,Principal[] issuers){return supports(new String[]{type},issuers)?new String[]{alias}:null;}
            @Override public String chooseClientAlias(String[] types,Principal[] issuers,Socket socket){return supports(types,issuers)?alias:null;}
            @Override public String chooseEngineClientAlias(String[] types,Principal[] issuers,SSLEngine engine){return supports(types,issuers)?alias:null;}
            @Override public String[] getServerAliases(String type,Principal[] issuers){return null;}
            @Override public String chooseServerAlias(String type,Principal[] issuers,Socket socket){return null;}
            @Override public X509Certificate[] getCertificateChain(String requested){return alias.equals(requested)?chain.clone():null;}
            @Override public PrivateKey getPrivateKey(String requested){return alias.equals(requested)?key:null;}
        }};
    }
}
