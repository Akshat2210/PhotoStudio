package com.gurukripa.photostudio;
import org.junit.Test;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URL;
import java.security.cert.Certificate;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocketFactory;
import static org.junit.Assert.*;
public class PhotoApiTest {
    @Test(expected=IllegalArgumentException.class) public void rejectsHttp() { new PhotoApi("http://localhost:3847","abcdefghijklmnopqrstuvwxyz012345"); }
    @Test(expected=IllegalArgumentException.class) public void rejectsEmptyToken() { new PhotoApi("https://example.test",""); }
    @Test(expected=IllegalArgumentException.class) public void rejectsEmptyUploadBeforeNetwork() throws Exception { new PhotoApi("https://example.test","abcdefghijklmnopqrstuvwxyz012345").upload(new byte[0],"00017"); }
    @Test(expected=IllegalArgumentException.class) public void rejectsOversizeUploadBeforeNetwork() throws Exception { new PhotoApi("https://example.test","abcdefghijklmnopqrstuvwxyz012345").upload(new byte[12*1024*1024+1],"00017"); }
    @Test public void serverUploadFailureIsReportedAndConnectionClosed() throws Exception {
        class FailureConnection extends HttpsURLConnection {
            boolean closed;
            FailureConnection(URL url) { super(url); }
            @Override public void disconnect() { closed=true; }
            @Override public boolean usingProxy() { return false; }
            @Override public void connect() { }
            @Override public int getResponseCode() { return 401; }
            @Override public OutputStream getOutputStream() { return new ByteArrayOutputStream(); }
            @Override public String getCipherSuite() { return ""; }
            @Override public Certificate[] getLocalCertificates() { return null; }
            @Override public Certificate[] getServerCertificates() { return null; }
        }
        FailureConnection[] opened=new FailureConnection[1];
        SSLContext context=SSLContext.getInstance("TLS");context.init(null,null,null);SSLSocketFactory custom=context.getSocketFactory();
        PhotoApi api=new PhotoApi("https://example.test","abcdefghijklmnopqrstuvwxyz012345",url -> opened[0]=new FailureConnection(url),custom);
        try { api.upload(new byte[]{1,2,3},"00017"); fail("Expected server error"); }
        catch(IOException expected) { assertTrue(expected.getMessage().contains("401")); assertTrue(opened[0].closed); assertSame(custom,opened[0].getSSLSocketFactory()); assertSame(HttpsURLConnection.getDefaultHostnameVerifier(),opened[0].getHostnameVerifier()); }
    }
}
