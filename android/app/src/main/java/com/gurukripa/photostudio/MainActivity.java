package com.gurukripa.photostudio;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.*;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PICK=1, PHOTO=2, SCAN=3, EXPORT=4, IMPORT_CA=5, EXPORT_DEVICE_REQUEST=6, IMPORT_DEVICE_CERT=7;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private DraftStore store; private SecureSettings settings;
    private TrustedCertificateStore certificates; private String pendingCertificateOrigin;
    private DeviceIdentityStore identities; private String pendingDeviceOrigin;
    private File current, capture; private JSONObject state; private Bitmap original; private EditorView editor;
    private final ArrayList<String> history=new ArrayList<>(); private int historyIndex=-1;
    private final ArrayList<File> draftBatch=new ArrayList<>();
    private final java.util.HashSet<File> projectSavesInProgress=new java.util.HashSet<>();
    private TextView status; private EditText designField; private LinearLayout content;
    private AlertDialog priceEditorDialog;
    private AlertDialog overlayEditorDialog;
    private volatile int screenVersion;
    private int dp(float value) { return (int)(value*getResources().getDisplayMetrics().density+0.5f); }

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved); store=new DraftStore(this); settings=new SecureSettings(this); certificates=new TrustedCertificateStore(this);identities=new DeviceIdentityStore(this);
        if(saved!=null) { String pending=saved.getString("capture"); if(pending!=null) capture=new File(getCacheDir(),"camera/"+pending); pendingCertificateOrigin=saved.getString("certificateOrigin");pendingDeviceOrigin=saved.getString("deviceOrigin"); }
        home();
    }
    @Override public void onSaveInstanceState(Bundle out) { if(capture!=null) out.putString("capture",capture.getName()); if(pendingCertificateOrigin!=null)out.putString("certificateOrigin",pendingCertificateOrigin);if(pendingDeviceOrigin!=null)out.putString("deviceOrigin",pendingDeviceOrigin); super.onSaveInstanceState(out); }
    @Override public void onDestroy() { screenVersion++; io.shutdown(); super.onDestroy(); }
    private void page(String title,String subtitle) {
        screenVersion++; LinearLayout frame=new LinearLayout(this); frame.setOrientation(LinearLayout.VERTICAL); frame.setBackgroundColor(Color.rgb(250,248,244));
        TextView header=new TextView(this); header.setText(title); header.setTextColor(Color.rgb(63,45,30)); header.setTextSize(24); header.setTypeface(null,1); header.setPadding(dp(20),dp(18),dp(20),dp(4)); frame.addView(header);
        TextView sub=new TextView(this); sub.setText(subtitle); sub.setTextSize(14); sub.setTextColor(Color.DKGRAY); sub.setPadding(dp(20),0,dp(20),dp(10)); frame.addView(sub);
        ScrollView scroll=new ScrollView(this); content=new LinearLayout(this); content.setOrientation(LinearLayout.VERTICAL); content.setPadding(dp(16),dp(4),dp(16),dp(24)); scroll.addView(content); frame.addView(scroll,new LinearLayout.LayoutParams(-1,0,1)); setContentView(frame);
    }
    private Button button(String label,Runnable action) { Button b=new Button(this); b.setText(label); b.setAllCaps(false); b.setOnClickListener(v->action.run()); return b; }
    private void addButton(String label,Runnable action) { content.addView(button(label,action),new LinearLayout.LayoutParams(-1,dp(52))); }
    private TextView text(String value) { TextView t=new TextView(this); t.setText(value); t.setTextColor(Color.DKGRAY); t.setTextSize(14); t.setPadding(0,dp(8),0,dp(8)); return t; }
    private EditText field(String hint,String value) { EditText e=new EditText(this); e.setSingleLine(true); e.setHint(hint); e.setText(value); return e; }
    private LinearLayout row() { LinearLayout r=new LinearLayout(this); r.setOrientation(LinearLayout.HORIZONTAL); return r; }
    private void small(LinearLayout r,String label,Runnable action) { r.addView(button(label,action),new LinearLayout.LayoutParams(0,dp(48),1)); }
    private void message(String title,String message) { new AlertDialog.Builder(this).setTitle(title).setMessage(message).setPositiveButton("OK",null).show(); }
    private void toast(String value) { Toast.makeText(this,value,Toast.LENGTH_LONG).show(); }

    private void home() {
        page("Gurukripa Photo Studio","Photograph, edit and organize jewellery images.");
        addButton("Take a photo",()->capture(PHOTO));
        addButton("Choose photos",()->{ Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*").putExtra(Intent.EXTRA_ALLOW_MULTIPLE,true); startActivityForResult(i,PICK); });
        addButton("Local drafts",this::drafts);
        addButton("Server gallery",()->gallery("",false,0));
        addButton("Photo categories",()->categoryBrowser(null,0));
        addButton("Server setup",this::serverSettings);
        content.addView(text("Original photos stay in private local drafts. Price tags are snapshots and do not update billing prices."));
    }
    private void capture(int request) {
        try {
            File camera=new File(getCacheDir(),"camera"); if(!camera.exists()&&!camera.mkdirs()) throw new Exception("Cannot open camera storage.");
            capture=new File(camera,UUID.randomUUID()+".jpg"); if(!capture.createNewFile()) throw new Exception("Cannot create camera file.");
            Uri uri=new Uri.Builder().scheme("content").authority(getPackageName()+".camera").appendPath(capture.getName()).build();
            Intent intent=new Intent(MediaStore.ACTION_IMAGE_CAPTURE); intent.putExtra(MediaStore.EXTRA_OUTPUT,uri);
            intent.setClipData(ClipData.newRawUri("photo",uri)); intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
            startActivityForResult(intent,request);
        } catch(Exception e) { message("Camera unavailable", "Could not open the camera: "+e.getMessage()); }
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data); if(result!=RESULT_OK) return;
        if(request==IMPORT_CA) { importCertificate(data); return; }
        if(request==EXPORT_DEVICE_REQUEST) { exportDeviceRequest(data); return; }
        if(request==IMPORT_DEVICE_CERT) { importDeviceCertificate(data); return; }
        if(request==EXPORT) {
            if(data==null||data.getData()==null||editor==null) { message("Export unavailable","Open the draft and try again."); return; }
            try {
                Bitmap image=editor.export(); byte[] bytes;
                try { bytes=DraftStore.jpeg(image); } finally { image.recycle(); }
                try(java.io.OutputStream out=getContentResolver().openOutputStream(data.getData())) {
                    if(out==null)throw new Exception("Cannot write the chosen file."); out.write(bytes);
                }
                toast("Edited photo saved without camera metadata.");
            } catch(Exception e) { message("Export failed",e.getMessage()); }
            return;
        }
        if(request==SCAN) { scanCapture(); return; }
        if(request==PICK) { importSelection(data); return; }
        if(request!=PHOTO) return;
        Uri source=capture==null?null:Uri.fromFile(capture);
        if(source==null) { message("Photo unavailable","No image was returned."); return; }
        try {
            if(request==PHOTO) {
                source=new Uri.Builder().scheme("content").authority(getPackageName()+".camera").appendPath(capture.getName()).build();
            }
            File dir=store.importPhoto(source); if(request==PHOTO && capture!=null) capture.delete(); openDraft(dir);
        } catch(Exception e) { message("Could not import photo",e.getMessage()); }
    }
    private void importSelection(Intent data) {
        LinkedHashSet<Uri> selected=new LinkedHashSet<>();
        if(data!=null) {
            ClipData clips=data.getClipData();
            if(clips!=null) for(int i=0;i<clips.getItemCount();i++) { Uri uri=clips.getItemAt(i).getUri(); if(uri!=null)selected.add(uri); }
            if(data.getData()!=null)selected.add(data.getData());
        }
        if(selected.isEmpty()) { message("Photos unavailable","No images were returned."); return; }
        page("Importing photos","Saving selected photos as separate local drafts. Please keep the app open.");
        final int version=screenVersion; final String batchId=UUID.randomUUID().toString();
        io.execute(()->{
            ArrayList<File> imported=new ArrayList<>(); int failed=0, ungrouped=0;
            for(Uri uri:selected) {
                try {
                    File dir=store.importPhoto(uri);
                    try { JSONObject draft=store.load(dir); draft.put("importBatch",batchId).put("importOrder",imported.size()); store.save(dir,draft); imported.add(dir); }
                    catch(Exception e) { ungrouped++; }
                } catch(Exception e) { failed++; }
            }
            final int failures=failed, separate=ungrouped;
            runOnUiThread(()->{
                if(isDestroyed() || version!=screenVersion)return;
                if(imported.isEmpty()) { message("Import not completed","No photos could be added to the group. Check Local drafts for any saved photos, and check that images are readable and under 30 MiB each."); return; }
                openDraft(imported.get(0));
                if(failures>0 || separate>0) message("Some photos need attention",imported.size()+" photo(s) added to this group; "+failures+" could not be imported; "+separate+" saved separately. Check Local drafts and available storage.");
            });
        });
    }
    private void scanCapture() {
        if(capture==null) { message("Scan failed","No camera image was returned."); return; }
        try {
            BitmapFactory.Options opts=new BitmapFactory.Options(); opts.inSampleSize=2; Bitmap b=BitmapFactory.decodeFile(capture.getPath(),opts);
            if(b==null) throw new Exception("Could not read camera image.");
            int[] pixels=new int[b.getWidth()*b.getHeight()]; b.getPixels(pixels,0,b.getWidth(),0,0,b.getWidth(),b.getHeight());
            RGBLuminanceSource source=new RGBLuminanceSource(b.getWidth(),b.getHeight(),pixels);
            HashMap<DecodeHintType,Object> hints=new HashMap<>(); hints.put(DecodeHintType.TRY_HARDER,true);
            String value=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(source)),hints).getText(); b.recycle(); capture.delete();
            resolveScannedQr(value);
        } catch(Exception e) { message("Code not recognized","Try again with a clear, well-lit photo, or enter the Design ID manually."); }
    }
    private void applyScannedQr(String design,String value) {
        try {
            if(designField==null || state==null)return;
            designField.setText(DesignRules.validate(design));
            String prefix=state.optString("qrPrefix","");
            if(prefix.isEmpty() || !value.startsWith(prefix))prefix="";
            state.put("qrPrefix",prefix).put("qrBase",value.substring(prefix.length())).put("qrValue",value).put("qrDesign",DesignRules.validate(design));
            if(editor!=null)editor.invalidate(); checkpoint();
        } catch(Exception e) {message("Cannot use QR",e.getMessage());}
    }
    private void legacyScanChoice(String value,String reason) {
        String prefix=state==null?"":state.optString("qrPrefix","");
        String suggested=!prefix.isEmpty()&&value.startsWith(prefix)?value.substring(prefix.length()):value;
        EditText input=field("Design ID",suggested);
        new AlertDialog.Builder(this).setTitle("Choose Design ID").setMessage(reason+" You can enter the Design ID for this code.").setView(input)
            .setPositiveButton("Use",(d,w)->{try{String id=DesignRules.validate(input.getText().toString());if(id.isEmpty())message("Design ID required","Enter the Design ID for this QR code.");else applyScannedQr(id,value);}catch(Exception e){message("Invalid Design ID",e.getMessage());}}).setNegativeButton("Cancel",null).show();
    }
    private void resolveScannedQr(String value) {
        final int version=screenVersion;
        io.execute(()->{try {JSONArray matches=api().resolveQr(value);runOnUiThread(()->{
            if(version!=screenVersion || isDestroyed())return;
            if(matches.length()==1) {applyScannedQr(matches.optJSONObject(0).optString("designId"),value);return;}
            if(matches.length()>1) {String[] labels=new String[matches.length()];for(int i=0;i<labels.length;i++)labels[i]=matches.optJSONObject(i).optString("designId");
                new AlertDialog.Builder(this).setTitle("QR matches multiple designs").setItems(labels,(d,index)->applyScannedQr(labels[index],value)).setNegativeButton("Cancel",null).show();return;}
            legacyScanChoice(value,"This QR is not registered on the server.");
        });}catch(Exception e){runOnUiThread(()->{if(version==screenVersion&&!isDestroyed())legacyScanChoice(value,"Could not look up this QR on the server.");});}});
    }

    private void drafts() {
        page("Local drafts","Drafts remain on this phone until you remove the app.");
        File[] all=store.drafts(); java.util.Arrays.sort(all,(a,b)->Long.compare(b.lastModified(),a.lastModified()));
        if(all.length==0) content.addView(text("No drafts yet. Take or choose a photo to begin."));
        for(File dir:all) {
            try { JSONObject s=store.load(dir); String id=s.optString("design",""); String label=(id.isEmpty()?"No Design ID":id)+" • "+s.optString("status","LOCAL ONLY"); addButton(label,()->openDraft(dir)); }
            catch(Exception e) { content.addView(text("A draft could not be read. Its files have been kept.")); }
        }
        addButton("Back",this::home);
    }
    private void openDraft(File dir) {
        try {
            JSONObject nextState=store.load(dir); Bitmap nextOriginal=store.loadBitmap(dir); if(nextOriginal==null) throw new Exception("Original image is missing or unreadable.");
            if(nextState.optBoolean("projectSaving",false) && !projectSavesInProgress.contains(dir)) { nextState.put("projectSaving",false).put("status","UNCERTAIN — check editable server copy"); store.save(dir,nextState); }
            if("UPLOADING".equals(nextState.optString("status"))) { nextState.put("status","UNCERTAIN — check gallery before retry"); try { store.save(dir,nextState); } catch(Exception e) { nextOriginal.recycle(); throw e; } }
            if(original!=null&&!original.isRecycled()) original.recycle();
            current=dir; state=nextState; original=nextOriginal;
            draftBatch.clear(); String batch=state.optString("importBatch","");
            if(!batch.isEmpty()) {
                HashMap<File,Integer> ordering=new HashMap<>();
                for(File candidate:store.drafts()) try { JSONObject item=store.load(candidate); if(batch.equals(item.optString("importBatch",""))) {draftBatch.add(candidate);ordering.put(candidate,item.optInt("importOrder",0));} } catch(Exception ignored) { }
                draftBatch.sort((a,b)->Integer.compare(ordering.get(a),ordering.get(b)));
            }
            history.clear(); history.add(state.toString()); historyIndex=0; showEditor();
        } catch(Exception e) { message("Cannot open draft",e.getMessage()); }
    }
    private void navigateBatch(int direction) {
        int index=draftBatch.indexOf(current), next=index+direction;
        if(index<0 || next<0 || next>=draftBatch.size()) return;
        try { store.save(current,state); } catch(Exception e) { message("Draft not saved","The current photo could not be saved. Please try again before changing photos."); return; }
        openDraft(draftBatch.get(next));
    }
    private void saveState() { try { store.save(current,state); if(status!=null) status.setText("Draft: "+state.optString("status","LOCAL ONLY")); } catch(Exception e) { message("Draft not saved","Keep the app open and check phone storage. "+e.getMessage()); } }
    private void markEdited() throws Exception {
        state.put("editRevision",UUID.randomUUID().toString());
        String status=state.optString("status","LOCAL ONLY");
        if(status.startsWith("UPLOADED") || status.startsWith("LOCAL CHANGES")) state.put("status","LOCAL CHANGES — previous upload exists");
    }
    private void checkpoint() {
        try { String now=state.toString(); if(historyIndex>=0 && history.get(historyIndex).equals(now)) { saveState(); return; }
            markEdited(); now=state.toString();
            while(history.size()>historyIndex+1) history.remove(history.size()-1); history.add(now); if(history.size()>50) history.remove(0); historyIndex=history.size()-1; saveState();
        } catch(Exception e) { message("Draft not saved",e.getMessage()); }
    }
    private void put(String key,Object value) { try { state.put(key,value); editor.invalidate(); checkpoint(); } catch(Exception e) { message("Could not update",e.getMessage()); } }
    private void undo(int direction) {
        int target=historyIndex+direction; if(target<0||target>=history.size()) { toast("Nothing to "+(direction<0?"undo":"redo")); return; }
        try { String uploadStatus=state.optString("status","LOCAL ONLY"); String originalId=state.optString("originalRecordId",""); String editedId=state.optString("editedRecordId",""); JSONObject previous=state;
            historyIndex=target; state=new JSONObject(history.get(target)); state.put("status",uploadStatus);
            for(String key:new String[]{"projectId","projectRevision","projectServer","projectSaving","projectPending","projectPendingData","importBatch","importOrder"}) { if(previous.has(key))state.put(key,previous.get(key)); else state.remove(key); }
            if(!originalId.isEmpty())state.put("originalRecordId",originalId); if(!editedId.isEmpty())state.put("editedRecordId",editedId);
            markEdited(); saveState(); showEditor(); } catch(Exception e) { message("Could not restore edit",e.getMessage()); }
    }

    private void showEditor() {
        page("Edit photo","Drag the selected overlay. Pinch with two fingers to resize and rotate.");
        int batchIndex=draftBatch.indexOf(current);
        if(batchIndex>=0 && draftBatch.size()>1) {
            TextView swipe=text("Photo "+(batchIndex+1)+" of "+draftBatch.size()+" — swipe here to change photo");
            swipe.setGravity(Gravity.CENTER); swipe.setBackgroundColor(Color.rgb(235,228,218)); swipe.setContentDescription("Swipe left or right to change photo");
            final float[] start=new float[2];
            swipe.setOnTouchListener((v,event)->{
                if(event.getActionMasked()==MotionEvent.ACTION_DOWN) {start[0]=event.getX();start[1]=event.getY();v.getParent().requestDisallowInterceptTouchEvent(true);return true;}
                if(event.getActionMasked()==MotionEvent.ACTION_UP) {float dx=event.getX()-start[0],dy=event.getY()-start[1];v.getParent().requestDisallowInterceptTouchEvent(false);if(Math.abs(dx)>=dp(60) && Math.abs(dx)>Math.abs(dy))navigateBatch(dx<0?1:-1);return true;}
                if(event.getActionMasked()==MotionEvent.ACTION_CANCEL) {v.getParent().requestDisallowInterceptTouchEvent(false);return true;}
                return true;
            }); content.addView(swipe,new LinearLayout.LayoutParams(-1,dp(56)));
            LinearLayout navigation=row();
            Button previous=button("Previous photo",()->navigateBatch(-1)); previous.setEnabled(batchIndex>0); navigation.addView(previous,new LinearLayout.LayoutParams(0,dp(48),1));
            Button next=button("Next photo",()->navigateBatch(1)); next.setEnabled(batchIndex<draftBatch.size()-1); navigation.addView(next,new LinearLayout.LayoutParams(0,dp(48),1)); content.addView(navigation);
        }
        status=text("Draft: "+state.optString("status","LOCAL ONLY")); content.addView(status);
        designField=field("Design ID (optional; leading zeroes kept)",state.optString("design","")); content.addView(designField);
        designField.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s,int start,int count,int after) { }
            public void onTextChanged(CharSequence s,int start,int before,int count) { try { state.put("design",s.toString()); markEdited(); if(editor!=null) editor.invalidate(); saveState(); } catch(Exception ignored) { } }
            public void afterTextChanged(Editable e) { }
        });
        LinearLayout idActions=row(); small(idActions,"Scan code",()->capture(SCAN)); small(idActions,"Propose ID",()->{
            String proposal="GJ-"+UUID.randomUUID().toString().substring(0,8).toUpperCase(java.util.Locale.ROOT);
            new AlertDialog.Builder(this).setTitle("Proposed Design ID").setMessage(proposal+"\n\nNot verified as unique and not created in inventory.")
                    .setPositiveButton("Use proposal",(d,w)->designField.setText(proposal)).setNegativeButton("Cancel",null).show();
        }); content.addView(idActions);
        editor=new EditorView(this,original,state,this::checkpoint); content.addView(editor,new LinearLayout.LayoutParams(-1,dp(320)));
        content.addView(text("Selected layer: use the buttons below, then drag or pinch on the image."));
        LinearLayout layers=row(); small(layers,"Price",()->{editor.active="price";priceDialog();}); small(layers,"QR",()->{editor.active="qr";qrDialog();}); small(layers,"Text",()->{editor.active="text";textDialog("Text overlay","caption");}); content.addView(layers);
        LinearLayout edits=row(); small(edits,"Price style",this::priceDialog); small(edits,"Text",()->textDialog("Text overlay","caption")); small(edits,"QR setup",this::qrDialog); content.addView(edits);
        LinearLayout extras=row(); small(extras,"Tag templates",this::templates); small(extras,"Test QR",this::testQr); content.addView(extras);
        LinearLayout transforms=row(); small(transforms,"Rotate",()->{ try { state.put("rotation",(state.optInt("rotation",0)+90)%360); editor.rebuild(); checkpoint(); } catch(Exception ignored) { } });
        small(transforms,"Flip",()->{ try { state.put("flip",!state.optBoolean("flip",false)); editor.rebuild(); checkpoint(); } catch(Exception ignored) { } });
        small(transforms,"Crop",()->new AlertDialog.Builder(this).setTitle("Center crop").setItems(new String[]{"Original","Square 1:1","Portrait 4:5"},(d,i)->{ try { state.put("crop",i==0?0:i==1?1:0.8); editor.rebuild(); checkpoint(); } catch(Exception ignored) { } }).show()); content.addView(transforms);
        LinearLayout undoRow=row(); small(undoRow,"Undo",()->undo(-1)); small(undoRow,"Redo",()->undo(1)); small(undoRow,"Before / after",()->{editor.before=!editor.before;editor.invalidate();}); content.addView(undoRow);
        addButton("Reset edits",()->new AlertDialog.Builder(this).setTitle("Reset edits?").setMessage("The original photo and Design ID will be kept.").setPositiveButton("Reset",(d,w)->{
            try { JSONObject previous=state; String id=state.optString("design",""); String st=state.optString("status","LOCAL ONLY"); state=new JSONObject().put("design",id).put("status",st); for(String key:new String[]{"projectId","projectRevision","projectServer","projectSaving","projectPending","projectPendingData","importBatch","importOrder"})if(previous.has(key))state.put(key,previous.get(key)); checkpoint(); showEditor(); } catch(Exception e) { message("Reset failed",e.getMessage()); }
        }).setNegativeButton("Cancel",null).show());
        slider("Brightness","brightness",-0.5,0.5,0); slider("Contrast","contrast",0,2,1); slider("Saturation","saturation",0,2,1); slider("Warmth","warmth",-1,1,0);
        content.addView(text("Price on an exported photo is a snapshot and does not update your billing price."));
        addButton("Save edited image to phone",()->{ Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/jpeg"); i.putExtra(Intent.EXTRA_TITLE,"gurukripa-photo.jpg"); startActivityForResult(i,EXPORT); });
        addButton("Save editable photo to server",this::saveEditableProject);
        content.addView(text("Editable save keeps the original, edited image and layers together on the server."));
        addButton("Upload edited image",()->upload(false)); addButton("Upload original view (sanitized JPEG)",()->upload(true));
        content.addView(text("The two upload buttons above create separate, non-editable server records."));
        addButton("Back to drafts",this::drafts);
    }
    private void slider(String label,String key,double min,double max,double defaultValue) {
        TextView title=text(label); content.addView(title); SeekBar bar=new SeekBar(this); bar.setMax(200);
        bar.setProgress((int)Math.max(0,Math.min(200,(state.optDouble(key,defaultValue)-min)/(max-min)*200))); content.addView(bar);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s,int progress,boolean fromUser) { if(fromUser) try { state.put(key,min+(max-min)*progress/200.0); editor.invalidate(); } catch(Exception ignored) { } }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { checkpoint(); }
        });
    }
    private void textDialog(String title,String key) {
        if (overlayEditorDialog != null && overlayEditorDialog.isShowing()) return;
        EditText input=field(title,state.optString(key,""));
        overlayEditorDialog = new AlertDialog.Builder(this).setTitle(title).setView(input).setPositiveButton("Apply",(d,w)->{ editor.active="text"; put(key,input.getText().toString()); })
                .setNeutralButton("Remove",(d,w)->put(key,"")) .setNegativeButton("Cancel",null).create();
        overlayEditorDialog.setOnDismissListener(dialog -> overlayEditorDialog = null);
        overlayEditorDialog.show();
    }
    private void priceDialog() {
        if (priceEditorDialog != null && priceEditorDialog.isShowing()) return;
        LinearLayout form=new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(16),0,dp(16),0);
        EditText value=field("Price, for example ₹ 1,250",state.optString("price",""));
        value.setSingleLine(false);
        value.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE);
        value.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_ENTER_ACTION);
        value.setMinLines(2); value.setMaxLines(4); value.setHorizontallyScrolling(false);
        form.addView(value);
        Spinner font=new Spinner(this); String[] fonts={"sans","serif","monospace"}; font.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,fonts));
        int fontIndex=java.util.Arrays.asList(fonts).indexOf(state.optString("font","sans")); font.setSelection(Math.max(0,fontIndex)); form.addView(text("Font")); form.addView(font);
        Spinner textColor=new Spinner(this); String[] colorNames={"Black text","White text","Gold text"}; int[] colors={Color.BLACK,Color.WHITE,Color.rgb(145,96,14)};
        textColor.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,colorNames)); for(int i=0;i<colors.length;i++) if(colors[i]==state.optInt("priceColor",Color.BLACK)) textColor.setSelection(i); form.addView(textColor);
        Spinner background=new Spinner(this); String[] backgrounds={"White background","Black background","Gold background"}; int[] bg={Color.WHITE,Color.BLACK,Color.rgb(218,180,92)};
        background.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,backgrounds)); for(int i=0;i<bg.length;i++) if(bg[i]==state.optInt("priceBg",Color.WHITE)) background.setSelection(i); form.addView(background);
        form.addView(text("Background opacity")); SeekBar alpha=new SeekBar(this); alpha.setMax(255); alpha.setProgress(state.optInt("priceAlpha",220)); form.addView(alpha);
        priceEditorDialog = new AlertDialog.Builder(this).setTitle("Price tag").setView(form).setPositiveButton("Apply",(d,w)->{
            try { state.put("price",value.getText().toString()); state.put("font",fonts[font.getSelectedItemPosition()]); state.put("priceColor",colors[textColor.getSelectedItemPosition()]); state.put("priceBg",bg[background.getSelectedItemPosition()]); state.put("priceAlpha",alpha.getProgress()); editor.active="price"; editor.invalidate(); checkpoint(); }
            catch(Exception e) { message("Could not update price tag",e.getMessage()); }
        }).setNeutralButton("Remove",(d,w)->put("price","")).setNegativeButton("Cancel",null).create();
        priceEditorDialog.setOnDismissListener(dialog -> priceEditorDialog = null);
        priceEditorDialog.show();
    }
    private void qrDialog() {
        if (overlayEditorDialog != null && overlayEditorDialog.isShowing()) return;
        LinearLayout form=new LinearLayout(this); form.setOrientation(LinearLayout.VERTICAL); form.setPadding(dp(16),0,dp(16),0);
        form.addView(text("Default: Design ID + _default. Enter a custom value or choose a saved code. The prefix is included in the QR. Save the code or editable photo to make it searchable on the server."));
        final String id; try{id=DesignRules.validate(designField.getText().toString());}catch(Exception e){message("Invalid Design ID",e.getMessage());return;}
        String initial=state.has("qrValue")?state.optString("qrBase",state.optString("qrValue","")):state.optBoolean("showQr",false)?id:id.isEmpty()?"":DesignRules.defaultQr(id);
        EditText code=field("QR value",initial); form.addView(code);
        EditText prefix=field("Optional item-identifier prefix",state.has("qrValue")&&!state.has("qrBase")?"":state.optString("qrPrefix","")); form.addView(prefix);
        form.addView(button("Choose saved QR",()->{
            String design=DesignRules.validate(designField.getText().toString());if(design.isEmpty()){message("Design ID required","Enter a Design ID first.");return;}
            final int version=screenVersion;io.execute(()->{try{JSONArray codes=api().qrCodes(design);runOnUiThread(()->{
                if(version!=screenVersion || overlayEditorDialog==null || !overlayEditorDialog.isShowing())return;
                String[] options=new String[codes.length()];for(int i=0;i<options.length;i++)options[i]=codes.optJSONObject(i).optString("code");
                new AlertDialog.Builder(this).setTitle("Saved QR codes").setItems(options,(d,index)->{prefix.setText("");code.setText(options[index]);}).setNegativeButton("Cancel",null).show();
            });}catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Cannot load QR codes",safeError(e));});}});
        }));
        form.addView(button("Add QR to server",()->{
            final String design,selected;try{design=DesignRules.validate(designField.getText().toString());if(design.isEmpty())throw new IllegalArgumentException("Enter a Design ID first.");selected=DesignRules.codeContent(code.getText().toString(),prefix.getText().toString());}
            catch(Exception e){message("Cannot add QR",e.getMessage());return;}
            final int version=screenVersion;io.execute(()->{try{api().addQrCode(design,selected);runOnUiThread(()->{if(version==screenVersion)toast("QR code saved for this design.");});}catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Cannot add QR","The QR may already belong to another design. "+safeError(e));});}});
        }));
        form.addView(button("Remove saved custom QR",()->{
            final String design,selected;try{design=DesignRules.validate(designField.getText().toString());if(design.isEmpty())throw new IllegalArgumentException("Enter a Design ID first.");selected=DesignRules.codeContent(code.getText().toString(),prefix.getText().toString());}
            catch(Exception e){message("Cannot remove QR",e.getMessage());return;}
            new AlertDialog.Builder(this).setTitle("Remove custom QR?").setMessage("Printed labels using this code may no longer find this design. Saving an editable photo that uses it may register it again. The default QR cannot be removed.")
                .setPositiveButton("Remove",(d,w)->{final int version=screenVersion;io.execute(()->{try{api().removeQrCode(design,selected);runOnUiThread(()->{if(version==screenVersion)toast("Custom QR removed.");});}catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Cannot remove QR",safeError(e));});}});}).setNegativeButton("Cancel",null).show();
        }));
        ScrollView qrScroll=new ScrollView(this);qrScroll.addView(form);
        overlayEditorDialog = new AlertDialog.Builder(this).setTitle("QR code").setView(qrScroll).setPositiveButton("Show",(d,w)->{
            try { String design=DesignRules.validate(designField.getText().toString());if(design.isEmpty())throw new IllegalArgumentException("Enter a Design ID first.");String selected=DesignRules.codeContent(code.getText().toString(),prefix.getText().toString()); state.put("design",design); state.put("qrPrefix",prefix.getText().toString()); state.put("qrBase",code.getText().toString());state.put("qrValue",selected);state.put("qrDesign",design); state.put("showQr",true); editor.active="qr"; editor.invalidate(); checkpoint(); }
            catch(Exception e) { message("Cannot create QR",e.getMessage()); }
        }).setNeutralButton("Remove",(d,w)->put("showQr",false)).setNegativeButton("Cancel",null).create();
        overlayEditorDialog.setOnDismissListener(dialog -> overlayEditorDialog = null);
        overlayEditorDialog.show();
    }
    private void templates() {
        new AlertDialog.Builder(this).setTitle("Price-tag template").setItems(new String[]{"Light • bottom","Dark • top","Gold • bottom"},(d,index)->{
            try { state.put("priceBg",index==0?Color.WHITE:index==1?Color.BLACK:Color.rgb(218,180,92));
                state.put("priceColor",index==1?Color.WHITE:Color.BLACK); state.put("priceAlpha",230);
                state.put("priceX",0.5); state.put("priceY",index==1?0.15:0.85); editor.active="price"; editor.invalidate(); checkpoint(); }
            catch(Exception e) { message("Template error",e.getMessage()); }
        }).show();
    }
    private void testQr() {
        try {
            String value=state.has("qrValue")?state.optString("qrValue",""):DesignRules.qrContent(designField.getText().toString(),state.optString("qrPrefix",""));
            HashMap<EncodeHintType,Object> hints=new HashMap<>(); hints.put(EncodeHintType.MARGIN,4); hints.put(EncodeHintType.CHARACTER_SET,"UTF-8");
            BitMatrix bits=new MultiFormatWriter().encode(value,BarcodeFormat.QR_CODE,256,256,hints);
            int[] pixels=new int[256*256]; for(int y=0;y<256;y++) for(int x=0;x<256;x++) pixels[y*256+x]=bits.get(x,y)?Color.BLACK:Color.WHITE;
            String decoded=new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(256,256,pixels)))).getText();
            if(!value.equals(decoded)) throw new Exception("Decoded content differs.");
            message("QR test passed","The generated code decodes to: "+decoded+"\n\nAlso test the final exported image and physical tag with your scanner.");
        } catch(Exception e) { message("QR test failed",e.getMessage()); }
    }

    private PhotoApi api() throws Exception { String url=settings.url(); return new PhotoApi(url,settings.token(),certificates.socketFactory(url,identities.keyManagers(url))); }
    private void exportDeviceRequest(Intent data) {
        String origin=pendingDeviceOrigin;pendingDeviceOrigin=null;
        if(origin==null || data==null || data.getData()==null){message("Request not saved","Choose a destination for the device request.");return;}
        try {
            if(!origin.equals(CertificateSupport.origin(settings.url())))throw new IllegalStateException("The server address changed. Start the request again.");
            byte[] request=DeviceRequest.create(identities.keyPair(origin,false));
            try(java.io.OutputStream out=getContentResolver().openOutputStream(data.getData())) {if(out==null)throw new java.io.IOException("Cannot write the chosen file.");out.write(request);}
            message("Request saved","Transfer the request file to the desktop certificate manager. Your private key remains on this phone.");
        }catch(Exception e){message("Request not saved",e.getMessage());}
    }
    private void importDeviceCertificate(Intent data) {
        final String origin=pendingDeviceOrigin;pendingDeviceOrigin=null;
        if(origin==null || data==null || data.getData()==null){message("Device certificate unavailable","Choose the approved device certificate from the desktop.");return;}
        final Uri uri=data.getData();final int version=screenVersion;
        io.execute(()->{try {
            byte[] bytes;try(java.io.InputStream in=getContentResolver().openInputStream(uri);java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()) {
                if(in==null)throw new java.io.IOException("Cannot open the selected file.");byte[] buffer=new byte[4096];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>64*1024)throw new IllegalArgumentException("Device certificate exceeds 64 KiB.");out.write(buffer,0,n);}bytes=out.toByteArray();
            }
            if(!origin.equals(CertificateSupport.origin(settings.url())))throw new IllegalStateException("The saved server address changed. Choose the certificate again.");
            identities.importChain(origin,bytes);
            runOnUiThread(()->{if(version==screenVersion&&!isDestroyed()){message("Device certificate imported","This certificate belongs to the key on this phone. Use Test saved connection to check that the server has approved it.");serverSettings();}});
        }catch(Exception e){runOnUiThread(()->{if(version==screenVersion&&!isDestroyed())message("Device certificate not imported",e.getMessage()==null?"Choose the certificate approved for this phone.":e.getMessage());});}});
    }
    private void importCertificate(Intent data) {
        final String origin=pendingCertificateOrigin; pendingCertificateOrigin=null;
        if(origin==null || data==null || data.getData()==null) {message("Certificate unavailable","Choose a public CA certificate after saving the server address.");return;}
        final Uri uri=data.getData(); final int version=screenVersion;
        io.execute(()->{try {
            byte[] bytes;try(java.io.InputStream in=getContentResolver().openInputStream(uri);java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()) {
                if(in==null)throw new java.io.IOException("Cannot open the selected file.");byte[] buffer=new byte[4096];int n;
                while((n=in.read(buffer))!=-1){if(out.size()+n>64*1024)throw new IllegalArgumentException("Certificate exceeds 64 KiB.");out.write(buffer,0,n);}bytes=out.toByteArray();
            }
            java.security.cert.X509Certificate cert=CertificateSupport.parseCa(bytes);String fingerprint=CertificateSupport.fingerprint(cert);boolean replacing=certificates.hasStored(origin);
            runOnUiThread(()->{if(version!=screenVersion||isDestroyed())return;
                new AlertDialog.Builder(this).setTitle("Trust this CA certificate?")
                    .setMessage("Server: "+origin+"\n\nCertificate: "+cert.getSubjectX500Principal().getName()+"\nExpires: "+cert.getNotAfter()+"\n\nSHA-256 fingerprint:\n"+fingerprint+(replacing?"\n\nThis replaces the previously imported CA for this address.":"")+"\n\nCompare this fingerprint with the one shown by the certificate manager before trusting it.")
                    .setPositiveButton("Trust certificate",(d,w)->{try {
                        if(!origin.equals(CertificateSupport.origin(settings.url())))throw new IllegalStateException("The saved server address changed. Choose the certificate again.");
                        certificates.save(origin,cert);toast("Certificate saved for this server address.");serverSettings();
                    }catch(Exception e){message("Certificate not saved",e.getMessage());}}).setNegativeButton("Cancel",null).show();
            });
        }catch(Exception e){runOnUiThread(()->{if(version==screenVersion&&!isDestroyed())message("Certificate not imported",e.getMessage()==null?"Choose a valid public CA certificate.":e.getMessage());});}});
    }
    private void serverSettings() {
        page("Server setup","Use the HTTPS address and token configured on your photo server.");
        EditText url=field("https://server-name:3847",settings.url()); content.addView(url);
        EditText token=field("API token (leave blank to keep current token)",""); token.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD); content.addView(token);
        addButton("Save settings",()->{
            try { String t=token.getText().toString(); if(t.isEmpty()) t=settings.token(); settings.save(url.getText().toString().trim(),t); token.setText(""); toast("Server settings saved securely."); }
            catch(Exception e) { message("Settings not saved",e.getMessage()); }
        });
        try {java.security.cert.X509Certificate ca=certificates.load(settings.url());content.addView(text(ca==null?"Certificate: using built-in trust settings.":"Imported CA for saved address:\n"+CertificateSupport.fingerprint(ca)));}
        catch(Exception e){content.addView(text(settings.url().isEmpty()?"Save a server address to manage its certificate.":"The saved certificate is unavailable or expired; import a valid CA."));}
        addButton("Import CA certificate",()->{try {
            pendingCertificateOrigin=CertificateSupport.origin(settings.url());
            Intent intent=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
            startActivityForResult(intent,IMPORT_CA);
        }catch(Exception e){message("Save server address first",e.getMessage());}});
        addButton("Remove imported certificate",()->{try {
            final String origin=CertificateSupport.origin(settings.url());
            new AlertDialog.Builder(this).setTitle("Remove imported certificate?").setMessage("This removes the imported CA for "+origin+". The app will return to its built-in trust settings for this address.")
                .setPositiveButton("Remove",(d,w)->{try{certificates.remove(origin);toast("Imported certificate removed.");}catch(Exception e){message("Could not remove certificate",e.getMessage());}}).setNegativeButton("Cancel",null).show();
        }catch(Exception e){message("Save server address first",e.getMessage());}});
        addButton("Create device request",()->{try {
            final String origin=CertificateSupport.origin(settings.url());final int version=screenVersion;
            io.execute(()->{try {String fingerprint=DeviceRequest.publicKeyFingerprint(identities.keyPair(origin,true));runOnUiThread(()->{
                if(version!=screenVersion||isDestroyed())return;
                new AlertDialog.Builder(this).setTitle("Register this phone").setMessage("Server: "+origin+"\n\nDevice public-key SHA-256:\n"+fingerprint+"\n\nCompare this fingerprint with the desktop before approving the request. The private key stays on this phone.")
                    .setPositiveButton("Save request",(d,w)->{pendingDeviceOrigin=origin;Intent intent=new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("application/pkcs10").putExtra(Intent.EXTRA_TITLE,"gurukripa-device-request.csr");startActivityForResult(intent,EXPORT_DEVICE_REQUEST);}).setNegativeButton("Cancel",null).show();
            });}catch(Exception e){runOnUiThread(()->{if(version==screenVersion&&!isDestroyed())message("Cannot create device request",e.getMessage());});}});
        }catch(Exception e){message("Save server address first",e.getMessage());}});
        addButton("Import device certificate",()->{try {
            pendingDeviceOrigin=CertificateSupport.origin(settings.url());identities.keyPair(pendingDeviceOrigin,false);
            startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"),IMPORT_DEVICE_CERT);
        }catch(Exception e){pendingDeviceOrigin=null;message("Create a device request first",e.getMessage());}});
        try {String origin=CertificateSupport.origin(settings.url());content.addView(text("This phone's public-key SHA-256:\n"+DeviceRequest.publicKeyFingerprint(identities.keyPair(origin,false))));}
        catch(Exception ignored){content.addView(text("Create a device request to generate this phone's identity."));}
        addButton("Test saved connection",()->{ final int version=screenVersion; io.execute(()->{
            try { api().list("",0); runOnUiThread(()->{if(version==screenVersion) message("Connected","The photo server accepted the connection.");}); }
            catch(Exception e) { runOnUiThread(()->{if(version==screenVersion) message("Connection failed","Check the HTTPS address, server CA, approved device certificate, network and token. "+safeError(e));}); }
        }); });
        content.addView(text("Each phone needs its own approved device certificate. The device private key stays in Android Keystore. HTTPS hostname and server-certificate verification remain enabled."));
        addButton("Back",this::home);
    }
    private String safeError(Exception e) { return e instanceof java.net.SocketTimeoutException?"Connection timed out.":e instanceof java.net.UnknownHostException?"Server address was not found.":e instanceof javax.net.ssl.SSLException?"TLS connection failed. Check the server and device certificates.":e instanceof IllegalArgumentException?e.getMessage():e instanceof IllegalStateException?e.getMessage():e instanceof java.io.IOException && e.getMessage()!=null && e.getMessage().startsWith("Server returned HTTP ")?e.getMessage():"Please check the server and try again."; }

    private void upload(boolean raw) {
        try {
            String design=DesignRules.validate(designField.getText().toString());
            if(!raw && state.optBoolean("showQr",false) && state.has("qrValue") && !design.equals(state.optString("qrDesign","")))throw new IllegalArgumentException("Choose a QR code for the current Design ID first.");
            if(state.optString("status","").startsWith("UNCERTAIN") || state.optString("status","").equals("UPLOADING")) {
                new AlertDialog.Builder(this).setTitle("Check before retrying")
                        .setMessage("The previous upload may have reached the server. Check the server gallery first; retrying can create a duplicate.")
                        .setPositiveButton("Upload anyway",(d,w)->startUpload(raw)).setNegativeButton("Cancel",null).show();
            } else startUpload(raw);
        } catch(Exception e) { message("Cannot upload",e.getMessage()); }
    }
    private void startUpload(boolean raw) {
        final File target=current; final String design; final String revision;
        final byte[] bytes;
        try {
            design=DesignRules.validate(designField.getText().toString());
            revision=state.optString("editRevision","");
            Bitmap export=raw?original:editor.export();
            try { bytes=DraftStore.jpeg(export); } finally { if(!raw) export.recycle(); }
            state.put("status","UPLOADING"); store.save(current,state); status.setText("Draft: UPLOADING");
        } catch(Exception e) { message("Cannot prepare upload",e.getMessage()); return; }
        io.execute(()->{
            try {
                JSONObject result=api().upload(bytes,design);
                runOnUiThread(()->{ try { boolean active=target.equals(current)&&!isDestroyed(); JSONObject saved=active?state:store.load(target); boolean changed=!revision.equals(saved.optString("editRevision","")); saved.put("status",changed?"LOCAL CHANGES — previous upload exists":"UPLOADED — "+(raw?"original":"edited")+" record"); saved.put(raw?"originalRecordId":"editedRecordId",result.getString("id")); store.save(target,saved); if(active&&status!=null) status.setText("Draft: "+saved.optString("status")); if(!isDestroyed())toast("Uploaded as a separate server record."); } catch(Exception e) { if(!isDestroyed())message("Upload saved; draft update failed","The server accepted the photo. Check the gallery before retrying."); } });
            } catch(Exception error) {
                runOnUiThread(()->{ try { boolean active=target.equals(current)&&!isDestroyed(); JSONObject saved=active?state:store.load(target); saved.put("status","UNCERTAIN — check gallery before retry"); store.save(target,saved); if(active&&status!=null) status.setText("Draft: "+saved.optString("status")); } catch(Exception ignored) { }
                    if(!isDestroyed())message("Upload not confirmed","The photo may have reached the server. Check the gallery before retrying to avoid a duplicate. "+safeError(error)); });
            }
        });
    }
    private void saveEditableProject() {
        final File target=current; final String id,operation; final JSONObject pending; final PhotoApi client;
        try {
            if(projectSavesInProgress.contains(target)) { message("Save in progress","Wait for the current save to finish."); return; }
            String serverAddress=settings.url(); if(serverAddress==null || serverAddress.isEmpty())throw new IllegalArgumentException("Configure the server first.");
            String existingServer=state.optString("projectServer","");
            if(!existingServer.isEmpty() && !existingServer.equals(serverAddress))throw new IllegalArgumentException("This draft belongs to a different server. Reopen it from that server to save changes.");
            client=new PhotoApi(serverAddress,settings.token(),certificates.socketFactory(serverAddress,identities.keyManagers(serverAddress)));
            id=state.optString("projectId","").isEmpty()?UUID.randomUUID().toString():state.optString("projectId");
            String previous=state.optString("projectPending","");
            if(previous.isEmpty()) {
                operation=UUID.randomUUID().toString(); String design=DesignRules.validate(designField.getText().toString());
                if(state.optBoolean("showQr",false) && state.has("qrValue") && !design.equals(state.optString("qrDesign","")))throw new IllegalArgumentException("Choose a QR code for the current Design ID first.");
                JSONObject layers=new JSONObject(state.toString());
                for(String key:new String[]{"status","editRevision","originalRecordId","editedRecordId","importBatch","importOrder","projectId","projectRevision","projectServer","projectSaving","projectPending","projectPendingData"})layers.remove(key);
                layers.put("design",design);
                Bitmap image=editor.export(); byte[] edited; try {edited=DraftStore.jpeg(image);} finally {image.recycle();}
                store.savePendingImage(target,operation,edited);
                pending=new JSONObject().put("revision",state.optInt("projectRevision",0)).put("design",design).put("layers",layers).put("editRevision",state.optString("editRevision",""));
                state.put("projectPendingData",pending);
            } else {
                operation=previous; JSONObject stored=state.optJSONObject("projectPendingData"); pending=stored==null?null:new JSONObject(stored.toString());
            }
            state.put("projectId",id).put("projectServer",serverAddress).put("projectSaving",true).put("projectPending",operation);
            store.save(target,state);
            projectSavesInProgress.add(target);
        } catch(Exception e) {message("Cannot save editable photo",e.getMessage());return;}
        io.execute(()->{
            try {
                JSONObject confirmation=client.projectOperation(id,operation);
                if("unknown".equals(confirmation.optString("status"))) {
                    if(pending==null)throw new java.io.IOException("This older pending save has no saved upload snapshot. Check the server copy and keep this draft.");
                    int baseRevision=pending.getInt("revision"); byte[] originalBytes=null;
                    if(baseRevision==0) try(java.io.InputStream in=new java.io.FileInputStream(new File(target,"original"));java.io.ByteArrayOutputStream out=new java.io.ByteArrayOutputStream()) {
                        byte[] buffer=new byte[8192];int n;while((n=in.read(buffer))!=-1){if(out.size()+n>30*1024*1024)throw new java.io.IOException("Original exceeds 30 MiB.");out.write(buffer,0,n);}originalBytes=out.toByteArray();
                    }
                    confirmation=client.saveProject(id,operation,baseRevision,pending.getString("design"),pending.getJSONObject("layers"),originalBytes,store.loadPendingImage(target,operation));
                } else if(!"committed".equals(confirmation.optString("status")))throw new java.io.IOException("Unrecognized save status.");
                final int confirmedRevision=confirmation.getInt("revision"), currentRevision=confirmation.optInt("currentRevision",confirmedRevision);
                runOnUiThread(()->{try {JSONObject saved=target.equals(current)&&!isDestroyed()?state:store.load(target);
                    boolean changed=pending==null || !pending.optString("editRevision","").equals(saved.optString("editRevision",""));
                    String nextStatus=currentRevision>confirmedRevision?"LOCAL CHANGES — server has a newer version":changed?"LOCAL CHANGES — earlier save confirmed":"UPLOADED — editable server copy";
                    JSONObject updated=new JSONObject(saved.toString()).put("projectRevision",confirmedRevision).put("projectSaving",false).put("status",nextStatus);
                    updated.remove("projectPending"); updated.remove("projectPendingData"); store.save(target,updated);
                    saved.put("projectRevision",confirmedRevision).put("projectSaving",false).put("status",nextStatus);saved.remove("projectPending");saved.remove("projectPendingData");
                    store.removePendingImage(target,operation); if(target.equals(current)&&!isDestroyed()&&status!=null)status.setText("Draft: "+nextStatus);
                    if(!isDestroyed()) { if(currentRevision>confirmedRevision)message("Server has a newer version","Your earlier save was confirmed, but the server has a newer edit. Your local draft is kept; review both before saving again."); else if(changed)message("Earlier save confirmed","Your newer changes are kept in this draft. Save again to upload them."); else toast("Editable photo saved to server."); }
                }catch(Exception e){if(!isDestroyed())message("Save needs checking","The server accepted the photo, but the local draft could not be updated. Open the server copy before saving again.");}finally{projectSavesInProgress.remove(target);}});
            } catch(Exception error) {runOnUiThread(()->{try {JSONObject saved=target.equals(current)&&!isDestroyed()?state:store.load(target);saved.put("projectSaving",false).put("status","UNCERTAIN — check editable server copy");store.save(target,saved);if(target.equals(current)&&!isDestroyed()&&status!=null)status.setText("Draft: "+saved.optString("status"));}catch(Exception ignored){}
                projectSavesInProgress.remove(target);
                if(!isDestroyed()) {
                    if(error instanceof PhotoApi.ApiFailure && java.util.Arrays.asList("QR_CODE_CONFLICT","INVALID_QR_CODE","INVALID_QR_DESIGN").contains(((PhotoApi.ApiFailure)error).code)) {
                        new AlertDialog.Builder(this).setTitle("QR could not be saved").setMessage("The server rejected this QR. It may already belong to another design. You can discard this rejected save while keeping your local edits, then choose a different QR.")
                            .setPositiveButton("Discard rejected save",(d,w)->{try {
                                JSONObject saved=target.equals(current)&&!isDestroyed()?state:store.load(target);
                                if(!operation.equals(saved.optString("projectPending")))return;
                                JSONObject updated=new JSONObject(saved.toString()).put("projectSaving",false).put("status","LOCAL CHANGES — choose a QR");updated.remove("projectPending");updated.remove("projectPendingData");store.save(target,updated);
                                saved.put("projectSaving",false).put("status","LOCAL CHANGES — choose a QR");saved.remove("projectPending");saved.remove("projectPendingData");store.removePendingImage(target,operation);
                                if(target.equals(current)&&status!=null)status.setText("Draft: "+saved.optString("status"));
                            }catch(Exception ex){message("Could not clear rejected save","Your draft has been kept. "+safeError(ex));}}).setNegativeButton("Keep pending",null).show();
                    } else message("Save not confirmed","Your local draft and pending save are preserved. Try saving again to check or resume the same save. "+safeError(error));
                }});}
        });
    }
    private void openEditableProject(String id) {
        final int version=screenVersion; final String serverAddress=settings.url();
        io.execute(()->{File temporary=null;try {
            JSONObject project=api().project(id); byte[] originalBytes=api().image(id,false);
            temporary=File.createTempFile("server-photo-",".tmp",getCacheDir());
            try(java.io.FileOutputStream out=new java.io.FileOutputStream(temporary)){out.write(originalBytes);}
            File draft=store.importPhoto(Uri.fromFile(temporary));
            JSONObject layers=project.getJSONObject("layers"); layers.put("design",project.getJSONObject("photo").optString("designId",""));
            if(project.getJSONObject("photo").isNull("designId"))layers.put("design","");
            layers.put("projectId",id).put("projectRevision",project.getInt("revision")).put("projectServer",serverAddress).put("status","UPLOADED — editable server copy");
            store.save(draft,layers);
            runOnUiThread(()->{if(version==screenVersion&&!isDestroyed())openDraft(draft);});
        }catch(Exception e){runOnUiThread(()->{if(version==screenVersion&&!isDestroyed())message("Cannot open editable photo","Older uploads do not have saved editable layers. "+safeError(e));});}
        finally{if(temporary!=null)temporary.delete();}});
    }

    private void gallery(String search,boolean unlinked,int offset) {
        page("Server gallery","Images are loaded from the configured photo server.");
        EditText query=field("Exact Design ID",search); content.addView(query);
        LinearLayout filters=row(); small(filters,"Search",()->gallery(query.getText().toString().trim(),false,0)); small(filters,"Unlinked",()->gallery("",true,0)); small(filters,"All",()->gallery("",false,0)); content.addView(filters);
        TextView note=text(unlinked?"Showing unlinked photos from this page of 100 results.":"Page starts at "+offset+". Tap an item to preview or change its Design ID."); content.addView(note);
        LinearLayout results=new LinearLayout(this); results.setOrientation(LinearLayout.VERTICAL); content.addView(results);
        LinearLayout nav=row(); small(nav,"Previous",()->gallery(search,unlinked,Math.max(0,offset-100))); small(nav,"Next",()->gallery(search,unlinked,offset+100)); content.addView(nav);
        addButton("Back",this::home); final int version=screenVersion;
        io.execute(()->{
            try { JSONArray photos=api().list(search,offset);
                runOnUiThread(()->{
                    if(version!=screenVersion)return; int count=0;
                    for(int i=0;i<photos.length();i++) {
                        JSONObject p=photos.optJSONObject(i); if(p==null)continue;
                        String id=p.optString("id",""); String design=p.isNull("designId")?"":p.optString("designId","");
                        if(unlinked&&!design.isEmpty())continue; count++;
                        LinearLayout card=row(); card.setGravity(Gravity.CENTER_VERTICAL); ImageView thumbnail=new ImageView(this); thumbnail.setScaleType(ImageView.ScaleType.CENTER_CROP);
                        card.addView(thumbnail,new LinearLayout.LayoutParams(dp(72),dp(72)));
                        Button details=button((design.isEmpty()?"No Design ID":design)+"\nTap for photo details",()->photoDetails(id,design));
                        card.addView(details,new LinearLayout.LayoutParams(0,dp(72),1)); results.addView(card);
                        io.execute(()->{ try { if(version!=screenVersion)return; byte[] bytes=api().image(id,true); Bitmap b=BitmapFactory.decodeByteArray(bytes,0,bytes.length); runOnUiThread(()->{if(version==screenVersion) thumbnail.setImageBitmap(b);}); } catch(Exception ignored) { } });
                    }
                    if(count==0) results.addView(text("No matching photos on this page."));
                });
            } catch(Exception e) { runOnUiThread(()->{if(version==screenVersion) message("Gallery unavailable",safeError(e));}); }
        });
    }
    private void photoDetails(String id,String design) { photoDetails(id,design,null); }
    private void photoDetails(String id,String design,Runnable refresh) {
        LinearLayout box=new LinearLayout(this); box.setOrientation(LinearLayout.VERTICAL); box.setPadding(dp(16),0,dp(16),0);
        ImageView preview=new ImageView(this); preview.setAdjustViewBounds(true); box.addView(preview,new LinearLayout.LayoutParams(-1,dp(260)));
        EditText value=field("Design ID (blank unlinks)",design); box.addView(value);
        AlertDialog dialog=new AlertDialog.Builder(this).setTitle("Photo details").setView(box).setPositiveButton("Save Design ID",(d,w)->{
            final String selected; try { selected=DesignRules.validate(value.getText().toString()); } catch(Exception e) { message("Invalid Design ID",e.getMessage()); return; }
            io.execute(()->{try {api().assign(id,selected);runOnUiThread(()->toast("Photo association updated."));} catch(Exception e){runOnUiThread(()->message("Could not update",safeError(e)));}});
        }).setNeutralButton("Move to category",(d,w)->chooseCategory(null,selected->io.execute(()->{
            try { api().assignCategory(id,selected); runOnUiThread(()->{ toast("Photo category updated."); if(refresh!=null)refresh.run(); }); }
            catch(Exception e) { runOnUiThread(()->message("Could not move photo",safeError(e))); }
        }))).setNegativeButton("Close",null).create();
        box.addView(button("Open editable server photo",()->{dialog.dismiss();openEditableProject(id);})); dialog.show();
        io.execute(()->{ try { byte[] bytes; try {bytes=api().editedImage(id);} catch(java.io.IOException error) {if(error.getMessage()==null || !error.getMessage().contains("HTTP 404"))throw error;bytes=api().image(id,false);} BitmapFactory.Options bounds=new BitmapFactory.Options(); bounds.inJustDecodeBounds=true; BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
            BitmapFactory.Options options=new BitmapFactory.Options(); options.inSampleSize=1; while(bounds.outWidth/options.inSampleSize>2048||bounds.outHeight/options.inSampleSize>2048) options.inSampleSize*=2;
            Bitmap b=BitmapFactory.decodeByteArray(bytes,0,bytes.length,options); runOnUiThread(()->{if(dialog.isShowing())preview.setImageBitmap(b);});
        } catch(Exception e) {runOnUiThread(()->{if(dialog.isShowing())toast("Original photo could not be loaded.");});} });
    }
    private interface CategoryChoice { void selected(String id); }
    private String categoryPath(JSONArray all,JSONObject item) {
        ArrayList<String> names=new ArrayList<>(); JSONObject current=item;
        for(int steps=0; current!=null && steps<=all.length(); steps++) {
            names.add(0,current.optString("name")); String parent=current.isNull("parentId")?null:current.optString("parentId",null); current=null;
            if(parent!=null) for(int i=0;i<all.length();i++) { JSONObject candidate=all.optJSONObject(i); if(candidate!=null && parent.equals(candidate.optString("id"))) {current=candidate;break;} }
        }
        return android.text.TextUtils.join(" / ",names);
    }
    private void chooseCategory(String excluded,CategoryChoice action) {
        final int version=screenVersion;
        io.execute(()->{ try { JSONArray all=api().categories(); runOnUiThread(()->{
            if(version!=screenVersion)return;
            ArrayList<String> labels=new ArrayList<>(), ids=new ArrayList<>(); labels.add("Uncategorized / top level"); ids.add(null);
            for(int i=0;i<all.length();i++) { JSONObject c=all.optJSONObject(i); if(c==null || c.optString("id").equals(excluded))continue; labels.add(categoryPath(all,c)); ids.add(c.optString("id")); }
            new AlertDialog.Builder(this).setTitle("Choose category").setItems(labels.toArray(new String[0]),(d,index)->action.selected(ids.get(index))).setNegativeButton("Cancel",null).show();
        }); } catch(Exception e) { runOnUiThread(()->{if(version==screenVersion)message("Categories unavailable",safeError(e));}); } });
    }
    private void categoryNameDialog(String id,String parent,String initial) {
        EditText name=field("Category name",initial);
        new AlertDialog.Builder(this).setTitle(id==null?"New category":"Rename category").setView(name).setPositiveButton("Save",(d,w)->{
            String value=name.getText().toString().trim(); if(value.isEmpty()) { message("Name required","Enter a category name."); return; }
            final int version=screenVersion;
            io.execute(()->{ try { if(id==null)api().createCategory(value,parent); else api().updateCategory(id,new JSONObject().put("name",value));
                runOnUiThread(()->{if(version==screenVersion)categoryBrowser(id==null?parent:id,0);});
            } catch(Exception e) { runOnUiThread(()->{if(version==screenVersion)message("Could not save category","Check the name is unique in this category, then try again. "+safeError(e));}); } });
        }).setNegativeButton("Cancel",null).show();
    }
    private void categoryBrowser(String selected,int offset) {
        page("Photo categories","Browse folders and organize your server photos.");
        LinearLayout crumbs=new LinearLayout(this); crumbs.setOrientation(LinearLayout.VERTICAL); content.addView(crumbs);
        LinearLayout folders=new LinearLayout(this); folders.setOrientation(LinearLayout.VERTICAL); content.addView(folders);
        addButton("New category here",()->categoryNameDialog(null,selected,""));
        if(selected==null) addButton("Uncategorized photos",()->categoryPhotos("uncategorized","Uncategorized",0));
        else {
            addButton("Photos in this category",()->categoryPhotos(selected,"Category photos",0));
            addButton("Rename category",()->{
                final int version=screenVersion; io.execute(()->{try {JSONArray all=api().categories(); JSONObject match=null; for(int i=0;i<all.length();i++){JSONObject c=all.optJSONObject(i);if(c!=null&&selected.equals(c.optString("id"))){match=c;break;}} final JSONObject found=match;
                    runOnUiThread(()->{if(version==screenVersion && found!=null)categoryNameDialog(selected,null,found.optString("name"));});
                }catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Categories unavailable",safeError(e));});}});
            });
            addButton("Move category",()->chooseCategory(selected,target->{
                final int version=screenVersion; io.execute(()->{try {api().updateCategory(selected,new JSONObject().put("parentId",target==null?JSONObject.NULL:target)); runOnUiThread(()->{if(version==screenVersion)categoryBrowser(selected,0);});}
                catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Could not move category","Choose a different parent outside this category and its subcategories. "+safeError(e));});}});
            }));
            addButton("Delete empty category",()->new AlertDialog.Builder(this).setTitle("Delete category?").setMessage("Only empty categories can be deleted. Photos and subcategories must be moved first.").setPositiveButton("Delete",(d,w)->{
                final int version=screenVersion; io.execute(()->{try {api().deleteCategory(selected);runOnUiThread(()->{if(version==screenVersion)categoryBrowser(null,0);});}catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Could not delete category","Move any photos and subcategories first. "+safeError(e));});}});
            }).setNegativeButton("Cancel",null).show());
        }
        addButton("Back to home",this::home); final int version=screenVersion;
        io.execute(()->{try {JSONArray all=api().categories(); runOnUiThread(()->{
            if(version!=screenVersion)return; JSONObject current=null;
            for(int i=0;i<all.length();i++){JSONObject c=all.optJSONObject(i);if(c!=null&&selected!=null&&selected.equals(c.optString("id")))current=c;}
            if(selected!=null && current==null) {message("Category unavailable","It may have been removed. Return to the top level.");return;}
            crumbs.addView(button("All categories",()->categoryBrowser(null,0)));
            if(current!=null) {
                ArrayList<JSONObject> ancestors=new ArrayList<>(); JSONObject cursor=current;
                for(int steps=0;cursor!=null && steps<=all.length();steps++){ancestors.add(0,cursor);String parent=cursor.isNull("parentId")?null:cursor.optString("parentId",null);cursor=null;if(parent!=null)for(int i=0;i<all.length();i++){JSONObject c=all.optJSONObject(i);if(c!=null&&parent.equals(c.optString("id"))){cursor=c;break;}}}
                for(JSONObject c:ancestors){String id=c.optString("id");crumbs.addView(button("› "+c.optString("name"),()->categoryBrowser(id,0)));}
            }
            int count=0; for(int i=0;i<all.length();i++){JSONObject c=all.optJSONObject(i);if(c==null)continue;String parent=c.isNull("parentId")?null:c.optString("parentId",null);if(!java.util.Objects.equals(selected,parent))continue;count++;String id=c.optString("id");folders.addView(button("📁 "+c.optString("name"),()->categoryBrowser(id,0)));}
            if(count==0)folders.addView(text("No subcategories here."));
        });}catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Categories unavailable",safeError(e));});}});
    }
    private void categoryPhotos(String category,String title,int offset) {
        page(title,"Photos directly in this category. Tap a photo to preview or move it.");
        LinearLayout results=new LinearLayout(this); results.setOrientation(LinearLayout.VERTICAL); content.addView(results);
        LinearLayout nav=row(); small(nav,"Previous",()->categoryPhotos(category,title,Math.max(0,offset-100))); small(nav,"Next",()->categoryPhotos(category,title,offset+100)); content.addView(nav);
        addButton("Back to categories",()->categoryBrowser(category.equals("uncategorized")?null:category,0)); final int version=screenVersion;
        io.execute(()->{try {JSONArray photos=api().listCategory(category,offset);runOnUiThread(()->{
            if(version!=screenVersion)return; if(photos.length()==0)results.addView(text("No photos on this page."));
            for(int i=0;i<photos.length();i++){JSONObject p=photos.optJSONObject(i);if(p==null)continue;String id=p.optString("id"), design=p.isNull("designId")?"":p.optString("designId","");
                LinearLayout card=row();ImageView thumb=new ImageView(this);thumb.setScaleType(ImageView.ScaleType.CENTER_CROP);card.addView(thumb,new LinearLayout.LayoutParams(dp(72),dp(72)));
                card.addView(button(design.isEmpty()?"Photo (no Design ID)":design,()->photoDetails(id,design,()->categoryPhotos(category,title,offset))),new LinearLayout.LayoutParams(0,dp(72),1));results.addView(card);
                io.execute(()->{try{byte[] bytes=api().image(id,true);Bitmap b=BitmapFactory.decodeByteArray(bytes,0,bytes.length);runOnUiThread(()->{if(version==screenVersion)thumb.setImageBitmap(b);});}catch(Exception ignored){}});
            }
        });}catch(Exception e){runOnUiThread(()->{if(version==screenVersion)message("Photos unavailable",safeError(e));});}});
    }
    @Override public void onBackPressed() { home(); }
}
