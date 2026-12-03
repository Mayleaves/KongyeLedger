package com.tencent.mm;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.ImageView;
import android.graphics.BitmapFactory;
import java.io.File;

/** Screenshot replay fixture. Install only on an isolated emulator, never a physical phone. */
public class WechatReplayActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN |
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        ImageView image = new ImageView(this);
        image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        image.setBackgroundColor(0xffededed);
        image.setImageBitmap(BitmapFactory.decodeFile(new File(getExternalFilesDir(null), "screen.png").getAbsolutePath()));
        image.setContentDescription("Payment screenshot replay fixture");
        setContentView(image);
    }
}
