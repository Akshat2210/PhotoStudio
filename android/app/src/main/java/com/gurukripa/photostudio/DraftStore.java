package com.gurukripa.photostudio;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Matrix;
import android.media.ExifInterface;
import android.net.Uri;
import android.util.AtomicFile;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.UUID;

final class DraftStore {
    private static final long MAX_INPUT = 30L * 1024 * 1024;
    final Context context;
    final File root;
    DraftStore(Context c) { context=c; root=new File(c.getFilesDir(),"drafts"); if (!root.exists() && !root.mkdirs()) throw new IllegalStateException("Cannot create drafts folder."); }
    File[] drafts() { File[] dirs=root.listFiles(File::isDirectory); return dirs == null ? new File[0] : dirs; }
    File importPhoto(Uri uri) throws Exception {
        File dir=new File(root, UUID.randomUUID().toString());
        if (!dir.mkdir()) throw new IllegalStateException("Cannot create draft.");
        File original=new File(dir,"original"); long size=0;
        try (InputStream in=context.getContentResolver().openInputStream(uri); FileOutputStream out=new FileOutputStream(original)) {
            if (in==null) throw new IllegalArgumentException("Cannot open selected image.");
            byte[] buffer=new byte[8192]; int n;
            while((n=in.read(buffer))!=-1) { size+=n; if(size>MAX_INPUT) throw new IllegalArgumentException("Photo exceeds the 30 MiB import limit."); out.write(buffer,0,n); }
        } catch (Exception e) { original.delete(); dir.delete(); throw e; }
        if (size==0) { original.delete(); dir.delete(); throw new IllegalArgumentException("The selected photo is empty."); }
        Bitmap test=loadBitmap(dir); if(test==null) { original.delete(); dir.delete(); throw new IllegalArgumentException("Cannot read this photo. Use JPEG, PNG or WebP."); } test.recycle();
        save(dir,new JSONObject().put("status","LOCAL ONLY"));
        return dir;
    }
    JSONObject load(File dir) throws Exception {
        AtomicFile state=new AtomicFile(new File(dir,"draft.json"));
        try(FileInputStream in=state.openRead(); ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buf=new byte[4096]; int n; while((n=in.read(buf))!=-1) { if(out.size()+n>256*1024) throw new IllegalStateException("Draft is too large."); out.write(buf,0,n); }
            return new JSONObject(out.toString("UTF-8"));
        } catch(java.io.FileNotFoundException e) { return new JSONObject(); }
    }
    void save(File dir, JSONObject json) throws Exception {
        AtomicFile file=new AtomicFile(new File(dir,"draft.json")); FileOutputStream out=null;
        try { out=file.startWrite(); out.write(json.toString().getBytes("UTF-8")); file.finishWrite(out); }
        catch(Exception e) { if(out!=null) file.failWrite(out); throw e; }
    }
    private AtomicFile pendingImage(File dir,String operation) {
        if(operation==null || !operation.matches("[a-fA-F0-9-]{36}"))throw new IllegalArgumentException("Invalid save ID.");
        return new AtomicFile(new File(dir,"pending-"+operation+".jpg"));
    }
    void savePendingImage(File dir,String operation,byte[] bytes) throws Exception {
        AtomicFile file=pendingImage(dir,operation); FileOutputStream out=null;
        try {out=file.startWrite();out.write(bytes);file.finishWrite(out);}
        catch(Exception e){if(out!=null)file.failWrite(out);throw e;}
    }
    byte[] loadPendingImage(File dir,String operation) throws Exception {
        try(FileInputStream in=pendingImage(dir,operation).openRead();ByteArrayOutputStream out=new ByteArrayOutputStream()) {
            byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>12*1024*1024)throw new IllegalStateException("Pending image is too large.");out.write(buffer,0,n);}return out.toByteArray();
        }
    }
    void removePendingImage(File dir,String operation) { pendingImage(dir,operation).delete(); }
    Bitmap loadBitmap(File dir) throws Exception {
        File original=new File(dir,"original");
        BitmapFactory.Options bounds=new BitmapFactory.Options(); bounds.inJustDecodeBounds=true; BitmapFactory.decodeFile(original.getPath(),bounds);
        if(bounds.outWidth<=0||bounds.outHeight<=0) return null;
        BitmapFactory.Options opts=new BitmapFactory.Options(); opts.inSampleSize=1;
        while(Math.max(bounds.outWidth,bounds.outHeight)/(opts.inSampleSize*2)>=2048) opts.inSampleSize*=2;
        Bitmap bitmap=BitmapFactory.decodeFile(original.getPath(),opts); if(bitmap==null) return null;
        int longest=Math.max(bitmap.getWidth(),bitmap.getHeight());
        if(longest>2048) {
            float scale=2048f/longest;
            Bitmap resized=Bitmap.createScaledBitmap(bitmap,Math.max(1,Math.round(bitmap.getWidth()*scale)),Math.max(1,Math.round(bitmap.getHeight()*scale)),true);
            if(resized!=bitmap) bitmap.recycle(); bitmap=resized;
        }
        try {
            int orientation=new ExifInterface(original.getPath()).getAttributeInt(ExifInterface.TAG_ORIENTATION,ExifInterface.ORIENTATION_NORMAL);
            Matrix matrix=new Matrix();
            switch(orientation) {
                case ExifInterface.ORIENTATION_ROTATE_90: matrix.postRotate(90); break;
                case ExifInterface.ORIENTATION_ROTATE_180: matrix.postRotate(180); break;
                case ExifInterface.ORIENTATION_ROTATE_270: matrix.postRotate(270); break;
                case ExifInterface.ORIENTATION_FLIP_HORIZONTAL: matrix.postScale(-1,1); break;
                case ExifInterface.ORIENTATION_FLIP_VERTICAL: matrix.postScale(1,-1); break;
                case ExifInterface.ORIENTATION_TRANSPOSE: matrix.postRotate(90); matrix.postScale(-1,1); break;
                case ExifInterface.ORIENTATION_TRANSVERSE: matrix.postRotate(270); matrix.postScale(-1,1); break;
                default: return bitmap;
            }
            Bitmap rotated=Bitmap.createBitmap(bitmap,0,0,bitmap.getWidth(),bitmap.getHeight(),matrix,true);
            if(rotated!=bitmap) bitmap.recycle(); return rotated;
        } catch(Exception ignored) { return bitmap; }
    }
    static byte[] jpeg(Bitmap bitmap) throws Exception {
        ByteArrayOutputStream out=new ByteArrayOutputStream();
        if(!bitmap.compress(Bitmap.CompressFormat.JPEG,90,out)) throw new IllegalStateException("Could not export image.");
        byte[] bytes=out.toByteArray();
        ExportRules.validate(bytes.length, bitmap.getWidth(), bitmap.getHeight());
        return bytes;
    }
}
