package com.gurukripa.photostudio;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import javax.net.ssl.HttpsURLConnection;

final class PhotoApi {
    private static final int MAX_UPLOAD = 12 * 1024 * 1024;
    private final String base, token;
    interface ConnectionOpener { HttpsURLConnection open(URL url) throws IOException; }
    private final ConnectionOpener opener;
    PhotoApi(String base, String token) {
        this(base, token, url -> (HttpsURLConnection) url.openConnection());
    }
    PhotoApi(String base, String token, ConnectionOpener opener) {
        if (base == null || !base.startsWith("https://") || token == null || token.isEmpty())
            throw new IllegalArgumentException("Configure an HTTPS server and token first.");
        this.base = base; this.token = token; this.opener = opener;
    }
    private HttpsURLConnection connection(String path, String method) throws IOException {
        HttpsURLConnection c = opener.open(new URL(base + path));
        c.setConnectTimeout(10000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method); c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }
    private byte[] response(HttpsURLConnection c, int limit) throws Exception {
        try {
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) throw new IOException("Server returned HTTP " + status + ". Check the server and token.");
            try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] b = new byte[8192]; int n, total = 0;
                while ((n = in.read(b)) != -1) { total += n; if (total > limit) throw new IOException("Server response is too large."); out.write(b,0,n); }
                return out.toByteArray();
            }
        } finally { c.disconnect(); }
    }
    JSONArray list(String design, int offset) throws Exception {
        String path = "/api/photos?limit=100&offset=" + offset;
        if (design != null && !design.isEmpty()) path += "&designId=" + URLEncoder.encode(design, StandardCharsets.UTF_8.name());
        return new JSONObject(new String(response(connection(path,"GET"), 1024*1024), StandardCharsets.UTF_8)).getJSONArray("photos");
    }
    byte[] image(String id, boolean thumbnail) throws Exception {
        if (!id.matches("[a-fA-F0-9-]{36}")) throw new IOException("Invalid photo identifier.");
        return response(connection("/api/photos/"+id+(thumbnail?"/thumbnail":"/original"),"GET"), MAX_UPLOAD + 1024);
    }
    void assign(String id, String design) throws Exception {
        if (!id.matches("[a-fA-F0-9-]{36}")) throw new IOException("Invalid photo identifier.");
        HttpsURLConnection c=connection("/api/photos/"+id,"PATCH");
        c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json");
        byte[] body=new JSONObject().put("designId", design.isEmpty()?JSONObject.NULL:DesignRules.validate(design)).toString().getBytes(StandardCharsets.UTF_8);
        try(OutputStream out=c.getOutputStream()){out.write(body);}
        response(c,64*1024);
    }
    JSONObject upload(byte[] photo, String designId) throws Exception {
        if (photo.length == 0 || photo.length > MAX_UPLOAD) throw new IllegalArgumentException("Export must be at most 12 MiB.");
        String design=DesignRules.validate(designId), boundary="photo-"+UUID.randomUUID();
        HttpsURLConnection c=connection("/api/photos","POST"); c.setDoOutput(true);
        c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
        try (OutputStream out=c.getOutputStream()) {
            if (!design.isEmpty()) {
                out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"designId\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
                out.write(design.getBytes(StandardCharsets.UTF_8)); out.write("\r\n".getBytes(StandardCharsets.UTF_8));
            }
            out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\"photo\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\n").getBytes(StandardCharsets.UTF_8));
            out.write(photo); out.write(("\r\n--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        return new JSONObject(new String(response(c,64*1024),StandardCharsets.UTF_8)).getJSONObject("photo");
    }
}
