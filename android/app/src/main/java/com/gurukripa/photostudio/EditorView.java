package com.gurukripa.photostudio;

import android.content.Context;
import android.graphics.*;
import android.view.MotionEvent;
import android.view.View;
import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.MultiFormatWriter;
import com.google.zxing.common.BitMatrix;
import org.json.JSONObject;
import java.util.HashMap;
import java.util.Map;

/** Canvas coordinates are relative to the displayed photo, so exports keep overlay positions. */
final class EditorView extends View {
    Bitmap original, transformed;
    JSONObject state;
    String active="price";
    boolean before;
    Runnable changed;
    final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    final RectF imageRect=new RectF();
    float lastX,lastY,lastDistance,lastAngle;
    int pointers;
    EditorView(Context c, Bitmap source, JSONObject initial, Runnable changed) {
        super(c); original=source; state=initial; this.changed=changed; setBackgroundColor(Color.rgb(235,232,226)); rebuild();
    }
    void rebuild() {
        if (transformed != null && transformed != original) transformed.recycle();
        double ratio=state.optDouble("crop",0); int w=original.getWidth(), h=original.getHeight(), cw=w, ch=h;
        if(ratio>0) { if((double)w/h>ratio) cw=Math.max(1,(int)(h*ratio)); else ch=Math.max(1,(int)(w/ratio)); }
        Matrix m=new Matrix(); if(state.optBoolean("flip",false)) m.postScale(-1,1); m.postRotate(state.optInt("rotation",0));
        transformed=Bitmap.createBitmap(original,(w-cw)/2,(h-ch)/2,cw,ch,m,true);
        invalidate();
    }
    @Override protected void onDraw(Canvas canvas) { super.onDraw(canvas); render(canvas,getWidth(),getHeight(),before); }
    void render(Canvas canvas,int width,int height,boolean showOriginal) {
        Bitmap image=showOriginal?original:transformed;
        if(image==null||width<=0||height<=0) return;
        float scale=Math.min((float)width/image.getWidth(),(float)height/image.getHeight());
        float w=image.getWidth()*scale,h=image.getHeight()*scale;
        RectF rect=new RectF((width-w)/2,(height-h)/2,(width+w)/2,(height+h)/2);
        if(!showOriginal) imageRect.set(rect);
        paint.setColor(Color.WHITE); paint.setAlpha(255); paint.setColorFilter(showOriginal?null:filter());
        canvas.drawBitmap(image,null,rect,paint); paint.setColorFilter(null);
        if(!showOriginal) { drawPrice(canvas,rect); drawText(canvas,rect); drawQr(canvas,rect); }
    }
    private ColorMatrixColorFilter filter() {
        float saturation=(float)state.optDouble("saturation",1), contrast=(float)state.optDouble("contrast",1);
        float brightness=(float)state.optDouble("brightness",0)*255, warmth=(float)state.optDouble("warmth",0)*35;
        ColorMatrix sat=new ColorMatrix(); sat.setSaturation(saturation);
        float offset=brightness+128*(1-contrast);
        ColorMatrix adjust=new ColorMatrix(new float[]{contrast,0,0,0,offset+warmth,0,contrast,0,0,offset,0,0,contrast,0,offset-warmth,0,0,0,1,0});
        adjust.preConcat(sat); return new ColorMatrixColorFilter(adjust);
    }
    private void position(Canvas c,RectF r,String key) {
        c.translate(r.left+(float)state.optDouble(key+"X",0.5)*r.width(),r.top+(float)state.optDouble(key+"Y",0.5)*r.height());
        c.rotate((float)state.optDouble(key+"Angle",0));
    }
    private void drawPrice(Canvas c,RectF r) {
        String text=state.optString("price",""); if(text.isEmpty()) return;
        c.save(); position(c,r,"price"); float size=r.width()*(float)state.optDouble("priceScale",0.075);
        paint.setTypeface(typeface()); paint.setTextSize(size); paint.setColor(state.optInt("priceColor",Color.BLACK));
        String[] lines=text.replace("\r\n","\n").replace('\r','\n').split("\n",-1);
        float tw=0; for(String line:lines) tw=Math.max(tw,paint.measureText(line));
        float pad=size*0.3f; Paint.FontMetrics fm=paint.getFontMetrics();
        float lineHeight=fm.descent-fm.ascent+fm.leading;
        RectF bg=new RectF(-tw/2-pad,fm.ascent-pad/2,tw/2+pad,fm.descent+(lines.length-1)*lineHeight+pad/2);
        paint.setColor(state.optInt("priceBg",Color.WHITE)); paint.setAlpha(state.optInt("priceAlpha",220)); c.drawRoundRect(bg,pad,pad,paint);
        paint.setAlpha(255); paint.setColor(state.optInt("priceColor",Color.BLACK));
        for(int i=0;i<lines.length;i++) c.drawText(lines[i],-paint.measureText(lines[i])/2,i*lineHeight,paint);
        c.restore();
    }
    private Typeface typeface() { String f=state.optString("font","sans"); return Typeface.create(f,Typeface.BOLD); }
    private void drawText(Canvas c,RectF r) {
        String text=state.optString("caption",""); if(text.isEmpty()) return;
        c.save(); position(c,r,"text"); paint.setTextSize(r.width()*(float)state.optDouble("textScale",0.05)); paint.setTypeface(Typeface.DEFAULT_BOLD);
        paint.setColor(Color.WHITE); paint.setShadowLayer(3,1,1,Color.BLACK); c.drawText(text,-paint.measureText(text)/2,0,paint); paint.clearShadowLayer(); c.restore();
    }
    private void drawQr(Canvas c,RectF r) {
        if(!state.optBoolean("showQr",false)) return;
        try {
            String content=state.has("qrValue")?state.optString("qrValue",""):DesignRules.qrContent(state.optString("design",""),state.optString("qrPrefix",""));
            Map<EncodeHintType,Object> hints=new HashMap<>(); hints.put(EncodeHintType.MARGIN,4); hints.put(EncodeHintType.CHARACTER_SET,"UTF-8");
            BitMatrix bits=new MultiFormatWriter().encode(content,BarcodeFormat.QR_CODE,256,256,hints);
            Bitmap qr=Bitmap.createBitmap(256,256,Bitmap.Config.ARGB_8888);
            int[] px=new int[256*256]; for(int y=0;y<256;y++) for(int x=0;x<256;x++) px[y*256+x]=bits.get(x,y)?Color.BLACK:Color.WHITE;
            qr.setPixels(px,0,256,0,0,256,256);
            c.save(); position(c,r,"qr"); float side=r.width()*(float)state.optDouble("qrScale",0.23); paint.setAlpha(255);
            c.drawBitmap(qr,null,new RectF(-side/2,-side/2,side/2,side/2),paint); c.restore(); qr.recycle();
        } catch(Exception ignored) { /* Validation is shown before enabling the overlay. */ }
    }
    @Override public boolean onTouchEvent(MotionEvent e) {
        if(before || imageRect.isEmpty()) return false;
        int a=e.getActionMasked();
        if(a==MotionEvent.ACTION_DOWN) {
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(true);
            lastX=e.getX(); lastY=e.getY(); pointers=1; return true;
        }
        if(a==MotionEvent.ACTION_POINTER_DOWN && e.getPointerCount()>=2) {
            pointers=2; lastDistance=distance(e); lastAngle=angle(e); return true;
        }
        if(a==MotionEvent.ACTION_MOVE) {
            try {
                if(pointers>=2 && e.getPointerCount()>=2) {
                    float d=distance(e), angle=angle(e); double base=active.equals("qr")?0.23:active.equals("price")?0.075:0.05;
                    double current=state.optDouble(active+"Scale",base);
                    state.put(active+"Scale",Math.max(0.025,Math.min(0.8,current*d/Math.max(1,lastDistance))));
                    state.put(active+"Angle",state.optDouble(active+"Angle",0)+angle-lastAngle);
                    lastDistance=d; lastAngle=angle;
                } else {
                    double x=state.optDouble(active+"X",0.5)+(e.getX()-lastX)/imageRect.width();
                    double y=state.optDouble(active+"Y",0.5)+(e.getY()-lastY)/imageRect.height();
                    state.put(active+"X",Math.max(0,Math.min(1,x))); state.put(active+"Y",Math.max(0,Math.min(1,y)));
                    lastX=e.getX(); lastY=e.getY();
                }
                invalidate();
            } catch(Exception ignored) { }
            return true;
        }
        if(a==MotionEvent.ACTION_POINTER_UP) {
            int remaining=e.getActionIndex()==0?1:0;
            lastX=e.getX(remaining); lastY=e.getY(remaining); pointers=1; return true;
        }
        if(a==MotionEvent.ACTION_UP || a==MotionEvent.ACTION_CANCEL) {
            if(getParent()!=null) getParent().requestDisallowInterceptTouchEvent(false);
            if(changed!=null) changed.run(); return true;
        }
        return true;
    }
    private float distance(MotionEvent e) { return (float)Math.hypot(e.getX(1)-e.getX(0),e.getY(1)-e.getY(0)); }
    private float angle(MotionEvent e) { return (float)Math.toDegrees(Math.atan2(e.getY(1)-e.getY(0),e.getX(1)-e.getX(0))); }
    Bitmap export() {
        Bitmap result=Bitmap.createBitmap(transformed.getWidth(),transformed.getHeight(),Bitmap.Config.ARGB_8888);
        RectF previous=new RectF(imageRect);
        try { render(new Canvas(result),result.getWidth(),result.getHeight(),false); }
        finally { imageRect.set(previous); }
        return result;
    }
}
