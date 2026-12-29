package app.veil.scan;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import androidx.test.platform.app.InstrumentationRegistry;
import com.googlecode.tesseract.android.TessBaseAPI;
import org.junit.Test;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import static org.junit.Assert.*;

/** JNI callback and model-loading smoke test, also runnable against the R8 APK. */
public class CameraTranslationReleaseTest {
    @Test public void nativeOcrSurvivesReleaseShrinking() throws Exception {
        assertTrue(android.os.Build.MODEL.toLowerCase().contains("sdk"));
        android.content.Context context=InstrumentationRegistry.getInstrumentation().getTargetContext();
        File root=new File(context.getCacheDir(),"ocr-release-test");
        File directory=new File(root,"tessdata");assertTrue(directory.mkdirs()||directory.isDirectory());
        File model=new File(directory,"eng.traineddata");
        try(InputStream input=InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("ocr/eng.traineddata");FileOutputStream output=new FileOutputStream(model)){
            byte[] buffer=new byte[65536];int count;while((count=input.read(buffer))>=0)output.write(buffer,0,count);
        }
        Bitmap image=Bitmap.createBitmap(1000,300,Bitmap.Config.ARGB_8888);
        Canvas canvas=new Canvas(image);canvas.drawColor(Color.WHITE);
        Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);paint.setColor(Color.BLACK);paint.setTextSize(72);
        canvas.drawText("Hello world",64,180,paint);
        TessBaseAPI engine=new TessBaseAPI();
        try{
            assertTrue(engine.init(root.getAbsolutePath(),"eng",TessBaseAPI.OEM_LSTM_ONLY));
            engine.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT);engine.setImage(image);engine.getHOCRText(0);
            assertTrue(engine.getUTF8Text().contains("Hello"));
        }finally{engine.recycle();image.recycle();model.delete();directory.delete();root.delete();}
    }
}
