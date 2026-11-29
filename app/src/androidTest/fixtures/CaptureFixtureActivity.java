package com.eg.android.AlipayGphone;

import android.app.Activity;
import android.os.Bundle;
import android.widget.LinearLayout;
import android.widget.TextView;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/** Only installed on an isolated emulator, never on the user's phone. */
public class CaptureFixtureActivity extends Activity {
    @Override public void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        recreate();
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(32,100,32,32);
        content.setBackgroundColor(0xffffffff);
        setContentView(content);
        long paidAt=getIntent().getLongExtra("paidAt",System.currentTimeMillis());
        String supplied=getIntent().getStringExtra("merchant");
        String merchant=supplied==null ? "自动采集测试咖啡" : supplied;
        long leaveAfter=getIntent().getLongExtra("leaveAfter",0);
        long contentDelay=getIntent().getLongExtra("contentDelay",0);
        content.postDelayed(new Runnable() { @Override public void run() {
            add(content,merchant,26);
            add(content,"支付成功",30);
            add(content,"￥12.34",44);
            add(content,"支付时间",20);
            add(content,new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date(paidAt)),20);
        }},contentDelay);
        if(leaveAfter>0)content.postDelayed(new Runnable() { @Override public void run() {
            android.content.Intent home=new android.content.Intent(android.content.Intent.ACTION_MAIN);
            home.addCategory(android.content.Intent.CATEGORY_HOME);
            startActivity(home);
        }},leaveAfter);
    }
    private void add(LinearLayout root,String text,int size) {
        TextView view=new TextView(this);
        view.setText(text);
        view.setTextColor(0xff202020);
        view.setTextSize(size);
        view.setPadding(0,12,0,12);
        root.addView(view);
    }
}
