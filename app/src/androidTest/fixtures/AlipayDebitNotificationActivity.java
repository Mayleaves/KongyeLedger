package com.eg.android.AlipayGphone;

import android.app.Activity;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.TextView;

/** Emulator-only notification source; never install this fixture on a physical phone. */
public class AlipayDebitNotificationActivity extends Activity {
    @Override public void onNewIntent(android.content.Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        recreate();
    }
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (!Build.FINGERPRINT.contains("generic") && !Build.MODEL.contains("sdk_gphone")) {
            finish();
            return;
        }
        String body="你在测试出行旅游有限公司有一笔11.81元的免密/自动扣款支付，点击领取10个支付宝积分。";
        if(getIntent().hasExtra("body")) body=getIntent().getStringExtra("body");
        String title=getIntent().hasExtra("title") ? getIntent().getStringExtra("title") : "交易提醒";
        NotificationManager manager=getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel("debit-fixture", "Notification test", NotificationManager.IMPORTANCE_DEFAULT));
        manager.notify("debit-fixture", getIntent().getIntExtra("noticeId",71181),
            new Notification.Builder(this,"debit-fixture")
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle(title).setContentText(body)
                .setStyle(new Notification.BigTextStyle().bigText(body)).build());
        TextView label=new TextView(this);
        label.setText("支付宝通知联调样本（非支付宝）\n仅在模拟器验证通知采集，不进行支付。");
        label.setPadding(32,120,32,32);
        setContentView(label);
    }
}
