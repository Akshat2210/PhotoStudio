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
import javax.net.ssl.SSLSocketFactory;

final class PhotoApi {
    static final class ApiFailure extends IOException {
        final int status; final String code;
        ApiFailure(int status,String code) { super("Server returned HTTP "+status+". Check the server and token."); this.status=status; this.code=code; }
    }
    private static final int MAX_UPLOAD = 12 * 1024 * 1024;
    private final String base, token;
    interface ConnectionOpener { HttpsURLConnection open(URL url) throws IOException; }
    private final ConnectionOpener opener;
    private final SSLSocketFactory certificateFactory;
    PhotoApi(String base, String token) {
        this(base, token, url -> (HttpsURLConnection) url.openConnection(),null);
    }
    PhotoApi(String base,String token,SSLSocketFactory certificateFactory) {this(base,token,url -> (HttpsURLConnection)url.openConnection(),certificateFactory);}
    PhotoApi(String base, String token, ConnectionOpener opener) {
        this(base,token,opener,null);
    }
    PhotoApi(String base, String token, ConnectionOpener opener, SSLSocketFactory certificateFactory) {
        if (base == null || !base.startsWith("https://") || token == null || token.isEmpty())
            throw new IllegalArgumentException("Configure an HTTPS server and token first.");
        this.base = base; this.token = token; this.opener = opener; this.certificateFactory=certificateFactory;
    }
    private HttpsURLConnection connection(String path, String method) throws IOException {
        HttpsURLConnection c = opener.open(new URL(base + path));
        if(certificateFactory!=null)c.setSSLSocketFactory(certificateFactory);
        c.setConnectTimeout(10000); c.setReadTimeout(30000); c.setInstanceFollowRedirects(false);
        c.setRequestMethod(method); c.setRequestProperty("Authorization", "Bearer " + token);
        return c;
    }
    private byte[] response(HttpsURLConnection c, int limit) throws Exception {
        try {
            int status = c.getResponseCode();
            if (status < 200 || status >= 300) {
                String code="";
                try(InputStream in=c.getErrorStream();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
                    if(in!=null){byte[] b=new byte[2048];int n;while((n=in.read(b))!=-1 && out.size()+n<=65536)out.write(b,0,n);code=new JSONObject(out.toString("UTF-8")).getJSONObject("error").optString("code","");}
                } catch(Exception ignored) { }
                throw new ApiFailure(status,code);
            }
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
    JSONArray categories() throws Exception {
        return new JSONObject(new String(response(connection("/api/categories","GET"),1024*1024),StandardCharsets.UTF_8)).getJSONArray("categories");
    }
    JSONArray qrCodes(String design) throws Exception {
        String id=URLEncoder.encode(DesignRules.validate(design),StandardCharsets.UTF_8.name()).replace("+","%20");
        return new JSONObject(new String(response(connection("/api/designs/"+id+"/qr-codes","GET"),1024*1024),StandardCharsets.UTF_8)).getJSONArray("codes");
    }
    void addQrCode(String design,String code) throws Exception {
        String id=URLEncoder.encode(DesignRules.validate(design),StandardCharsets.UTF_8.name()).replace("+","%20");
        jsonRequest("/api/designs/"+id+"/qr-codes","POST",new JSONObject().put("code",code));
    }
    void removeQrCode(String design,String code) throws Exception {
        String id=URLEncoder.encode(DesignRules.validate(design),StandardCharsets.UTF_8.name()).replace("+","%20");
        jsonRequest("/api/designs/"+id+"/qr-codes","DELETE",new JSONObject().put("code",code));
    }
    JSONArray resolveQr(String value) throws Exception {
        String encoded=URLEncoder.encode(value,StandardCharsets.UTF_8.name());
        return new JSONObject(new String(response(connection("/api/qr/resolve?value="+encoded,"GET"),1024*1024),StandardCharsets.UTF_8)).getJSONArray("matches");
    }
    JSONArray listCategory(String category, int offset) throws Exception {
        String path="/api/photos?limit=100&offset="+offset+"&categoryId="+URLEncoder.encode(category,StandardCharsets.UTF_8.name());
        return new JSONObject(new String(response(connection(path,"GET"),1024*1024),StandardCharsets.UTF_8)).getJSONArray("photos");
    }
    private void jsonRequest(String path,String method,JSONObject body) throws Exception {
        HttpsURLConnection c=connection(path,method);
        if(body!=null) { c.setDoOutput(true); c.setRequestProperty("Content-Type","application/json");
            try(OutputStream out=c.getOutputStream()) { out.write(body.toString().getBytes(StandardCharsets.UTF_8)); } }
        response(c,64*1024);
    }
    void createCategory(String name,String parent) throws Exception {
        jsonRequest("/api/categories","POST",new JSONObject().put("name",name).put("parentId",parent==null?JSONObject.NULL:parent));
    }
    void updateCategory(String id,JSONObject changes) throws Exception { jsonRequest("/api/categories/"+id,"PUT",changes); }
    void deleteCategory(String id) throws Exception { jsonRequest("/api/categories/"+id,"DELETE",null); }
    void assignCategory(String photo,String category) throws Exception {
        jsonRequest("/api/photos/"+photo+"/category","PUT",new JSONObject().put("categoryId",category==null?JSONObject.NULL:category));
    }
    byte[] image(String id, boolean thumbnail) throws Exception {
        if (!id.matches("[a-fA-F0-9-]{36}")) throw new IOException("Invalid photo identifier.");
        return response(connection("/api/photos/"+id+(thumbnail?"/thumbnail":"/original"),"GET"), 30 * 1024 * 1024 + 1024);
    }
    JSONObject project(String id) throws Exception {
        if(!id.matches("[a-fA-F0-9-]{36}"))throw new IOException("Invalid photo identifier.");
        return new JSONObject(new String(response(connection("/api/photos/"+id+"/project","GET"),512*1024),StandardCharsets.UTF_8));
    }
    JSONObject projectOperation(String id,String operation) throws Exception {
        if(!id.matches("[a-fA-F0-9-]{36}") || !operation.matches("[a-fA-F0-9-]{36}"))throw new IOException("Invalid save identifier.");
        return new JSONObject(new String(response(connection("/api/projects/"+id+"/operations/"+operation,"GET"),64*1024),StandardCharsets.UTF_8));
    }
    byte[] editedImage(String id) throws Exception {
        if(!id.matches("[a-fA-F0-9-]{36}"))throw new IOException("Invalid photo identifier.");
        return response(connection("/api/photos/"+id+"/edited","GET"),MAX_UPLOAD+1024);
    }
    JSONObject saveProject(String id,String operation,int revision,String design,JSONObject layers,byte[] original,byte[] edited) throws Exception {
        if(!id.matches("[a-fA-F0-9-]{36}") || !operation.matches("[a-fA-F0-9-]{36}"))throw new IllegalArgumentException("Invalid project identifier.");
        if(edited.length==0 || edited.length>MAX_UPLOAD || (revision==0 && (original==null || original.length==0 || original.length>30*1024*1024)))throw new IllegalArgumentException("Photo exceeds the upload limit.");
        String boundary="project-"+UUID.randomUUID(); HttpsURLConnection c=connection("/api/projects/"+id,"PUT");
        c.setDoOutput(true); c.setChunkedStreamingMode(8192); c.setRequestProperty("Content-Type","multipart/form-data; boundary="+boundary);
        try(OutputStream out=c.getOutputStream()) {
            writeField(out,boundary,"operation",operation); writeField(out,boundary,"revision",String.valueOf(revision));
            writeField(out,boundary,"designId",DesignRules.validate(design)); writeField(out,boundary,"layers",layers.toString());
            if(original!=null)writeFile(out,boundary,"original",original);
            writeFile(out,boundary,"edited",edited);
            out.write(("--"+boundary+"--\r\n").getBytes(StandardCharsets.UTF_8));
        }
        return new JSONObject(new String(response(c,64*1024),StandardCharsets.UTF_8));
    }
    private static void writeField(OutputStream out,String boundary,String name,String value) throws IOException {
        out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+name+"\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(value.getBytes(StandardCharsets.UTF_8)); out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }
    private static void writeFile(OutputStream out,String boundary,String name,byte[] value) throws IOException {
        out.write(("--"+boundary+"\r\nContent-Disposition: form-data; name=\""+name+"\"; filename=\"photo\"\r\nContent-Type: application/octet-stream\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(value); out.write("\r\n".getBytes(StandardCharsets.UTF_8));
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
