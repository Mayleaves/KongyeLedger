package com.kongye.ledger

import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.NotificationManager
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper

internal fun collectorStopTime(context: Context): Long {
    if (Build.VERSION.SDK_INT < 30) return 0
    val exit = runCatching {
        context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(context.packageName, 0, 8)
            .firstOrNull { it.processName == context.packageName && it.reason == ApplicationExitInfo.REASON_USER_REQUESTED &&
                it.description.orEmpty().contains("OneKeyClean", true) &&
                System.currentTimeMillis() - it.timestamp < 24L * 60 * 60 * 1000 }
    }.getOrNull() ?: return 0
    return exit.timestamp
}

internal fun Store.collectorsRecovered():Boolean {
    val notifications=setting("notifications","true")=="true" &&
        paymentNotificationChannels.values.any { notificationChannelEnabled(it) }
    val screen=setting("screenRecognition","false")=="true"
    val sms=setting("sms","true")=="true"
    return (!notifications || notificationAccess(ctx) && PaymentListener.connected) &&
        (!screen || screenRecognitionStatus(ctx)=="active") && (!sms || smsListeningStatus(ctx)=="active")
}

internal fun Store.updateCollectorStopNotice(eventAt:Long=setting("collectorStopAt").toLongOrNull() ?: 0,
    recovered:Boolean=collectorsRecovered(), now:Long=System.currentTimeMillis()) {
    if(eventAt>0 && setting("collectorStopAt")!=eventAt.toString())set("collectorStopAt",eventAt.toString())
    val dismissed=setting("collectorStopDismissedAt").toLongOrNull() ?: 0
    val recent=eventAt>0 && eventAt<=now && now-eventAt<24L*60*60*1000
    if(recent && recovered && eventAt>dismissed)set("collectorStopDismissedAt",eventAt.toString())
    val reason=if(recent && eventAt>dismissed && !recovered && setting("autoGuard","true")=="true")
        "此前一键清理曾中断记账。请检查后台自启动与省电设置；监听恢复后此提示会自动消失。" else ""
    if(setting("collectorStopReason")!=reason)set("collectorStopReason",reason)
}

internal fun Store.dismissCollectorStopNotice() {
    val eventAt=setting("collectorStopAt").toLongOrNull() ?: 0
    val dismissed=setting("collectorStopDismissedAt").toLongOrNull() ?: 0
    if(eventAt>dismissed)set("collectorStopDismissedAt",eventAt.toString())
    if(setting("collectorStopReason").isNotBlank())set("collectorStopReason","")
}

/** Health checks live with the system-bound collectors, without a foreground notification. */
internal object LedgerCaptureMonitor {
    private val handler=Handler(Looper.getMainLooper())
    private var app:Context?=null
    private var previous=""
    private val check=object:Runnable {
        override fun run() {
            val context=app ?: return
            val store=Store.get(context)
            if(store.setting("autoGuard","true")!="true")return
            PaymentListener.requestConnection(context)
            store.updateCollectorStopNotice()
            val state="${notificationAccess(context)}:${PaymentListener.connected}:${screenRecognitionStatus(context)}"
            if(previous!=state) {
                previous=state
                store.changed()
            }
            handler.postDelayed(this,15_000)
        }
    }

    fun refresh(context:Context) {
        val application=context.applicationContext
        handler.post {
            app=application
            application.getSystemService(NotificationManager::class.java).cancel(21)
            val store=Store.get(application)
            if(store.setting("backgroundGuardError").isNotBlank())store.set("backgroundGuardError","")
            handler.removeCallbacks(check)
            if(store.setting("autoGuard","true")=="true")handler.post(check)
        }
    }
}
