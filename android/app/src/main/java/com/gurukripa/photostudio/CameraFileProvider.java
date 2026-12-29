package com.gurukripa.photostudio;

import android.content.ContentProvider;
import android.content.ContentValues;
import android.database.Cursor;
import android.database.MatrixCursor;
import android.net.Uri;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;
import java.io.File;
import java.io.FileNotFoundException;

/** Grants a camera app temporary access only to a generated capture file. */
public final class CameraFileProvider extends ContentProvider {
    @Override public boolean onCreate() { return true; }
    @Override public String getType(Uri uri) { return "image/jpeg"; }
    @Override public ParcelFileDescriptor openFile(Uri uri, String mode) throws FileNotFoundException {
        String name = uri.getLastPathSegment();
        if (name == null || !name.matches("[0-9a-fA-F-]{36}\\.jpg")) throw new FileNotFoundException();
        File file = new File(new File(getContext().getCacheDir(), "camera"), name);
        if (!file.isFile()) throw new FileNotFoundException();
        return ParcelFileDescriptor.open(file, ParcelFileDescriptor.parseMode(mode));
    }
    @Override public Cursor query(Uri u,String[] p,String s,String[] a,String o) {
        String name=u.getLastPathSegment();
        if(name==null || !name.matches("[0-9a-fA-F-]{36}\\.jpg")) return null;
        File file=new File(new File(getContext().getCacheDir(),"camera"),name); if(!file.isFile()) return null;
        String[] columns=p==null?new String[]{OpenableColumns.DISPLAY_NAME,OpenableColumns.SIZE}:p;
        MatrixCursor cursor=new MatrixCursor(columns); Object[] values=new Object[columns.length];
        for(int i=0;i<columns.length;i++) {
            if(OpenableColumns.DISPLAY_NAME.equals(columns[i])) values[i]=name;
            else if(OpenableColumns.SIZE.equals(columns[i])) values[i]=file.length();
        }
        cursor.addRow(values); return cursor;
    }
    @Override public Uri insert(Uri u, ContentValues v) { throw new UnsupportedOperationException(); }
    @Override public int delete(Uri u,String s,String[] a) { throw new UnsupportedOperationException(); }
    @Override public int update(Uri u,ContentValues v,String s,String[] a) { throw new UnsupportedOperationException(); }
}
