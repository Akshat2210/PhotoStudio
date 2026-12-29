package com.gurukripa.photostudio;
import com.google.zxing.*;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.common.HybridBinarizer;
import org.junit.Test;
import static org.junit.Assert.assertEquals;
public class QrRoundTripTest {
    @Test public void generatedQrPreservesLeadingZeroes() throws Exception {
        String text=DesignRules.qrContent("00017","ID:");
        BitMatrix matrix=new MultiFormatWriter().encode(text,BarcodeFormat.QR_CODE,256,256);
        int[] pixels=new int[256*256]; for(int y=0;y<256;y++) for(int x=0;x<256;x++) pixels[y*256+x]=matrix.get(x,y)?0xff000000:0xffffffff;
        assertEquals(text,new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(new RGBLuminanceSource(256,256,pixels)))).getText());
    }
}
