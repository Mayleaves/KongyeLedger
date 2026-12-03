package com.kongye.ledger
import android.app.Instrumentation
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Bundle
import android.os.Build
import android.os.SystemClock
import android.os.Process
import android.content.Intent
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import org.json.JSONObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
class LedgerTests:Instrumentation(){
 private var mode: String? = null
 private var screenPackage: String? = null
 private var expectedCents: Long = 0
 private var screenshotNow: Long? = null
 private var screenshotZone: String? = null
 override fun onCreate(arguments:Bundle?){
  super.onCreate(arguments)
  mode = arguments?.getString("mode")
  screenPackage = arguments?.getString("screenPackage")
  expectedCents = arguments?.getString("expectedCents")?.toLongOrNull() ?: 0
  screenshotNow = arguments?.getString("now")?.toLongOrNull()
  screenshotZone = arguments?.getString("timezone")
  start()
 }
 override fun onStart(){val result=Bundle();try{
 require(targetContext.packageName.endsWith(".qa")) { "Tests must use the isolated QA package" }
 if(mode=="alipay-expense-points") {
  verifyAlipayExpensePoints()
  result.putString("stream","PASS: Alipay expense/details/points suffixes, original amount and time, automatic historical recovery, same notification deduplication, distinct payments, shared pocket and withdrawal exclusions")
  finish(RESULT_OK,result)
  return
 }
 if(mode=="alipay-redpacket") {
  verifyAlipayRedPacket()
  result.putString("stream","PASS: received Alipay red packet is income in red-packet category, gratitude prices excluded, unclaimed/ambiguous pages rejected and repeat reads deduplicated")
  finish(RESULT_OK,result)
  return
 }
 if(mode=="taobao-order") {
  verifyTaobaoOrder()
  result.putString("stream","PASS: Taobao paid order uses actual paid amount, payment time and transaction number; unpaid and ambiguous pages are rejected and repeated captures deduplicate")
  finish(RESULT_OK,result)
  return
 }
 if(mode=="alipay-debit") {
  verifyAlipayDebit()
  result.putString("stream","PASS: Alipay automatic debit notice, merchant, points exclusion, historical recovery, deduplication and incomplete/ambiguous rejection")
  finish(RESULT_OK,result)
  return
 }
 if(mode=="alipay-debit-prepare") {
  check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone"))
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  mapOf("autoGuard" to "true","notifications" to "true","screenRecognition" to "false","reminders" to "true",
   "channel:com.eg.android.AlipayGphone" to "true","parserRules" to "").forEach(store::set)
  result.putString("stream","PASS: isolated notification listener test prepared")
  finish(RESULT_OK,result)
  return
 }
 if(mode=="alipay-refund") {
  verifyAlipayRefund()
  result.putString("stream","PASS: actual Alipay refund notice, refund direction, historical automatic recovery, duplicate rejection, net expense and non-refund guards")
  finish(RESULT_OK,result)
  return
 }
 if(mode=="wechat-replay" || mode=="wechat-replay-prepare") {
  check(Build.FINGERPRINT.contains("generic") || Build.MODEL.contains("sdk_gphone")) { "Screenshot replay is emulator-only" }
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  mapOf("autoGuard" to "true","screenRecognition" to "true","reminders" to "true","channel:com.tencent.mm" to "true").forEach(store::set)
  if(mode=="wechat-replay-prepare") {
   result.putString("stream","PASS: isolated emulator replay storage and capture settings prepared")
   finish(RESULT_OK,result)
   return
  }
  awaitCondition("QA screen service was not connected") { PaymentScreenService.connected }
  targetContext.startActivity(Intent().setComponent(android.content.ComponentName("com.tencent.mm","com.tencent.mm.WechatReplayActivity"))
   .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
  awaitCondition("Screenshot replay was not automatically captured",60_000) { store.txns().any { it.cents==5400L } }
  check(store.txns().size==1)
  val item=store.txns().single()
  check(item.source=="自动" && item.status=="待确认" && item.events.size==1)
  check(store.rows("RawEvent").single().optString("source")=="screen")
  val manager=targetContext.getSystemService(NotificationManager::class.java)
  awaitCondition("Capture did not send the pending transaction notification") { manager.activeNotifications.any { it.id==11 } }
  SystemClock.sleep(6_000)
  check(store.txns().size==1)
  java.io.File(targetContext.getExternalFilesDir(null),"replay-result.json").writeText(item.json().toString())
  result.putString("stream","PASS: screenshot replay triggered accessibility capture, OCR, automatic pending transaction and notification; repeated reads did not duplicate it")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "recent-tasks") {
  verifyRecentTasks()
  result.putString("stream", "PASS: recent-task exclusion toggles, persists through a reopened settings instance, restores task visibility, and preserves the bookkeeping switch")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "stop-notice") {
  verifyStopNotice()
  result.putString("stream", "PASS: historical stop notice disappears on recovery, stays dismissed across reloads, new stops can alert, and old or paused notices stay hidden")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "alipay-notice") {
  verifyAlipayNotice()
  verifyAlipayDetail()
  result.putString("stream", "PASS: actual Alipay expense notice, pending review, historical recovery, repeat rejection and non-payment guards")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "apk-update") {
  verifyApkDownload()
  result.putString("stream", "PASS: local update download, integrity rejection, installed signing certificate and installer content URI")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "screen-image") {
  val previousZone = java.util.TimeZone.getDefault()
  screenshotZone?.let { java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone(it)) }
  val directory = targetContext.getExternalFilesDir(null)
  val bitmap = android.graphics.BitmapFactory.decodeFile(java.io.File(directory,"screen-fixture.png").absolutePath)
   ?: error("Missing screenshot fixture")
  val recognizer = com.google.mlkit.vision.text.TextRecognition.getClient(
   com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build())
  try {
   val text = com.google.android.gms.tasks.Tasks.await(recognizer.process(
    com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap,0)),30,java.util.concurrent.TimeUnit.SECONDS)
   val lines = text.textBlocks.flatMap { it.lines }
    .sortedWith(compareBy({it.boundingBox?.top ?: 0},{it.boundingBox?.left ?: 0})).joinToString("\n") { it.text }
   java.io.File(directory,"screen-ocr.txt").writeText(lines)
   val payments = ScreenPaymentParser.parsePayments(requireNotNull(screenPackage),lines,screenshotNow ?: System.currentTimeMillis())
   val payment = payments.singleOrNull { it.cents == expectedCents } ?: error("Screenshot payment not recognized")
   check(payment.cents == expectedCents) { "Screenshot payment amount mismatch" }
   java.io.File(directory,"screen-result.json").writeText(payment.json().toString())
   result.putString("stream", "PASS: captured screenshot recognized with the expected payment amount")
  } finally { recognizer.close(); bitmap.recycle(); java.util.TimeZone.setDefault(previousZone) }
  finish(RESULT_OK,result)
  return
 }
 if (mode == "listener") {
  verifyNotificationListener()
  result.putString("stream", "PASS: Android notification listener reconnected, received a notification and saved it automatically")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "capture-notifications") {
  verifyCaptureNotifications()
  result.putString("stream", "PASS: no standing guard notification; new captured payments notify, direct saves notify, and repeated events do not notify again")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "automatic-screen") {
  verifyAutomaticScreenCapture()
  result.putString("stream", "PASS: Android accessibility event triggered OCR and saved a payment automatically, with no direct ingest or manual entry, and repeated viewing did not duplicate it")
  finish(RESULT_OK,result)
  return
 }
 if (mode == "shopping-payments") {
  verifyShoppingPayments()
  result.putString("stream", "PASS: shopping channels, amount and merchant extraction, duplicate filtering and unpaid notice rejection")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "screen-payments" || mode == "screen-ocr") {
  verifyScreenPayments(mode == "screen-ocr")
  result.putString("stream", "PASS: local screen recognition, amount and time, pending review, repeated screens and notification deduplication")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "budgets") {
  verifyBudgetPeriods()
  result.putString("stream", "PASS: live daily quota, stale snapshot recovery, past-day history and budget periods")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "manual-entry") {
  verifyManualEntry()
  result.putString("stream", "PASS: independent entry categories survive backup and restore, and arithmetic keeps cent precision")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "webdav-password") {
  verifySavedWebDavPassword()
  result.putString("stream", "PASS: WebDAV password is encrypted, reusable, scoped to the saved account, and replaceable")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "github-updates") {
  verifyGitHubUpdates()
  verifyLauncherIcon()
  result.putString("stream", "PASS: numeric version comparison, stable release history, official APK links, and rate-limit feedback")
  finish(RESULT_OK, result)
  return
 }
 if (mode == "github-updates-live") {
  val versions = LedgerUpdates().check(targetContext.packageManager.getPackageInfo(targetContext.packageName, 0).versionName.orEmpty())
  val releases = versions.getJSONArray("releases")
  check(releases.length() > 0)
  result.putString("stream", "PASS: GitHub returned ${releases.length()} releases, latest ${releases.getJSONObject(0).getString("tag")}, comparison ${versions.getInt("comparison")}")
  finish(RESULT_OK, result)
  return
 }
 val s=Store.get(targetContext);s.db.clearAllTables();val now=System.currentTimeMillis()
 fun check(ok:Boolean,message:String){if(!ok)throw AssertionError(message)}
 check(cents("12.34")==1234L,"money precision")
 check(entryAmount("19.90+3.20−1.05")==2205L,"manual keypad arithmetic")
 check(runCatching{entryAmount("1.00+")}.isFailure,"unfinished expression")
 val parsed=s.ingest("notification","com.tencent.mm","微信支付","向瑞幸支付12.34元",now,"fixture1")!!
 check(parsed.cents==1234L&&parsed.merchant=="瑞幸"&&parsed.category=="餐饮","parse")
 check(s.ingest("notification","com.tencent.mm","微信支付","向瑞幸支付12.34元",now,"fixture1")==null,"raw dedupe")
 s.ingest("sms","95555","银行动账短信","尾号1234消费人民币12.34元，在瑞幸",now)
 check(s.txns().size==1&&s.txns().first().events.size==2,"cross-source merge")
 val samePrice=s.ingest("notification","com.eg.android.AlipayGphone","支付成功","商户：地铁，实付 ¥12.34",now+1000,"fixture2")!!
 check(samePrice.status=="待确认" && s.txns().size==2,"different merchants never merge merely because price matches")
 val withBalance=s.ingest("sms","95533","银行动账短信","卡尾号5678，余额人民币798.02元，于2026-11-11 08:09:10消费人民币3.50元，在瑞幸",now+2000)!!
 check(withBalance.cents==350L && withBalance.time < now && withBalance.account=="5678","SMS amount ignores balance and uses body time")
 val needsRules=s.ingest("notification","com.eg.android.AlipayGphone","支付","新格式 42.50，店铺：瑞幸",now,"fixture3")
 check(needsRules==null && s.rows("RawEvent").any { it.optString("reason").contains("金额") },"failed parse retained")
 val defaultRules=targetContext.assets.open("parser.json").bufferedReader().use { it.readText() }
 val updated=org.json.JSONArray(defaultRules)
 val custom=JSONObject().put("source","notification")
   .put("senders",org.json.JSONArray(listOf("com.eg.android.AlipayGphone")))
   .put("amount","新格式 ([0-9.]+)").put("merchant","店铺：([^，。]+)")
 updated.put(custom)
 s.importParser(updated.toString())
 check(s.reparse().contains("找回 1 条"),"rule import and historical reparse")
 check(s.reparse().contains("找回 0 条"),"reparse idempotence")
 s.importParser(defaultRules)
 s.split(s.txns().first { it.events.size==2 });check(s.txns().size==5,"split")
 val sale=Txn(cents=520,merchant="地铁",category="交通",time=now-60000)
 s.save(sale)
 val refund=Txn(cents=520,merchant="地铁",category="收入",time=now,direction="退款")
 s.linkRefund(refund)
 check(refund.refundOf==sale.id,"refund links to original")
 s.db.clearAllTables()
 val bill="交易时间,交易类型,交易对方,商品,收/支,金额(元),交易状态,交易单号\n2026-11-10 12:30:00,支付,瑞幸,咖啡,支出,19.90,支付成功,wx123\n"
 BillImport.run(s,bill.toByteArray());check(s.txns().size==1,"import")
 BillImport.run(s,bill.toByteArray());check(s.txns().size==1,"idempotent import")
 val backup=s.backup();s.db.clearAllTables();s.restore(backup);check(s.txns().size==1,"backup restore")
 val account=LedgerDavAccount("https://example.invalid/dav/账本","fixture","app-key")
 check(account.directory.pathSegments.last().isEmpty(),"WebDAV accepts directories with no trailing slash")
 check(account.backupDirectory.encodedPath.endsWith("/KongyeLedger/"),"WebDAV folder name")
 val directAccount=LedgerDavAccount(account.backupDirectory.toString(),"fixture","app-key")
 check(directAccount.file==account.file && directAccount.legacyFile==null,"WebDAV doesn't nest an explicitly named folder")
 val methods=mutableListOf<String>()
 var remoteBackup:String?=null
 var legacyBackup:String?=null
 var folderExists=false
 val fakeDav=OkHttpClient.Builder().addInterceptor { chain ->
  val request=chain.request()
  check(request.header("Authorization")==okhttp3.Credentials.basic("fixture","app-key"),"WebDAV basic authentication")
  methods.add(request.method)
  val (code,body)=when(request.method) {
   "PROPFIND" -> {
    check(request.header("Depth")=="0","WebDAV probe depth")
    val code=when(request.url) {
     account.directory -> 207
     account.backupDirectory -> if(folderExists)207 else 404
     else -> error("unexpected probe path")
    }
    code to ""
   }
   "MKCOL" -> {
    check(request.url==account.backupDirectory && !folderExists,"WebDAV creates the backup folder once")
    folderExists=true
    201 to ""
   }
   "PUT" -> {
    check(request.url==account.file && folderExists,"WebDAV upload path")
    remoteBackup=Buffer().apply { request.body!!.writeTo(this) }.readUtf8()
    201 to ""
   }
   "GET" -> {
    val contents=when(request.url) {
     account.file -> remoteBackup
     account.legacyFile -> legacyBackup
     else -> error("unexpected download path")
    }
    contents?.let { 200 to it } ?: (404 to "")
   }
   else -> error("unexpected request")
  }
  Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
   .message("Fixture").body(body.toResponseBody()).build()
 }.build()
 val dav=LedgerWebDav(fakeDav)
 check(runCatching { dav.download(account) }.exceptionOrNull() is LedgerDavException,"missing remote backup")
 legacyBackup=backup
 check(dav.download(account)==backup,"restore falls back to the old location")
 methods.clear()
 dav.test(account)
 dav.upload(account,backup)
 dav.upload(account,backup)
 s.db.clearAllTables()
 s.restore(dav.download(account))
 check(s.txns().size==1 && methods==listOf("PROPFIND","PROPFIND","MKCOL","PUT","PROPFIND","PUT","GET"),"WebDAV round trip")
 check(runCatching { LedgerDavAccount("http://example.invalid/dav/","fixture","app-key") }.isFailure,"WebDAV requires HTTPS")
 verifySavedWebDavPassword()
 val malformed=JSONObject(backup)
 val invalidRecord=JSONObject().put("id","bad").put("kind","Txn").put("payload",JSONObject())
 malformed.getJSONArray("records").put(invalidRecord)
 check(runCatching { s.restore(malformed.toString()) }.isFailure && s.txns().size==1,"reject malformed backup")
 s.db.clearAllTables();s.set("budget","300000");s.set("startDay","1")
 val today=LocalDate.now();val q=s.quota(today);s.save(Txn(cents=10000,merchant="测试",category="餐饮"));check(s.quota(today)==q,"daily quota fixed")
 check(s.spent(today)==10000L,"daily totals");check(BillImport.csv("a,b\n\"x,y\",\"z\"\"q\"").last()==listOf("x,y","z\"q"),"CSV quoting")
 s.db.clearAllTables();s.set("onboarded","false");result.putString("stream","PASS: keypad, parsing, dedupe, import, local and WebDAV backup, saved WebDAV password, malformed backup, and daily quota")
 finish(RESULT_OK,result)
 }catch(t:Throwable){result.putString("stream",t.stackTraceToString());finish(0,result)}}
 private fun verifyApkDownload() {
  val context=targetContext
  val bytes="local APK download fixture".toByteArray()
  val hash=java.security.MessageDigest.getInstance("SHA-256").digest(bytes).joinToString(""){"%02x".format(it)}
  val tag="v99.0.0"
  val url=LedgerUpdates.githubUrl("apk",tag)!!
  val asset=LedgerApkAsset(tag,url,bytes.size.toLong(),hash)
  var responseBytes=bytes
  val client=OkHttpClient.Builder().addInterceptor { chain ->
   check(chain.request().url.toString()==url)
   Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
    .body(responseBytes.toResponseBody()).build()
  }.build()
  val download=LedgerApkDownload(context,client)
  var progress=0L
  val file=download.download(asset){received,total->check(received in 0..total);progress=received}
  check(file.readBytes().contentEquals(bytes) && progress==bytes.size.toLong())
  check(runCatching{verifyLedgerUpdateApk(context,file)}.exceptionOrNull() is LedgerUpdateException)
  check(file.delete())
  responseBytes=bytes.copyOf().apply {this[0]=(this[0].toInt() xor 1).toByte()}
  check(runCatching{download.download(asset){_,_->}}.exceptionOrNull() is LedgerUpdateException)
  check(!file.exists() && !java.io.File(context.filesDir,"updates/download.apk.part").exists())
  check(runCatching{download.download(asset.copy(url="https://example.invalid/a.apk")){_,_->}}.isFailure)
  val ownApk=java.io.File(context.filesDir,"updates/qa-install-check.apk")
  try {
   java.io.File(context.applicationInfo.sourceDir).copyTo(ownApk,overwrite=true)
   verifyLedgerUpdateApk(context,ownApk)
   val intent=ledgerUpdateInstallIntent(context,ownApk)
   check(intent.action==Intent.ACTION_VIEW && intent.data?.scheme=="content")
   check(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
   context.contentResolver.openInputStream(intent.data!!)!!.use { check(it.read()==0x50 && it.read()==0x4b) }
  } finally {ownApk.delete()}
  var release=JSONObject().put("tag_name",tag).put("assets",org.json.JSONArray().put(JSONObject()
   .put("state","uploaded").put("browser_download_url",url).put("size",bytes.size).put("digest","sha256:$hash")))
  val catalogClient=OkHttpClient.Builder().addInterceptor { chain ->
   Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("Fixture")
    .body(release.toString().toResponseBody()).build()
  }.build()
  check(LedgerUpdates(catalogClient).apk(tag)==asset)
  release.put("draft",true)
  check(runCatching{LedgerUpdates(catalogClient).apk(tag)}.exceptionOrNull() is LedgerUpdateException)
 }

 private fun verifyGitHubUpdates() {
  val repo = "https://github.com/Mayleaves/KongyeLedger"
  val tag = "v0.3.20"
  val catalog = """[
   {"tag_name":"v0.3.9","name":"Earlier release","assets":[{"state":"uploaded","browser_download_url":"https://example.invalid/KongyeLedger-v0.3.9.apk"}]},
   {"tag_name":"v0.4.0","draft":true},
   {"tag_name":"v0.5.0","prerelease":true},
   {"tag_name":"v0.3.20","name":"Current release","body":"Changes","published_at":"2026-11-19T16:01:00Z","assets":[
     {"state":"uploaded","browser_download_url":"$repo/releases/download/$tag/KongyeLedger-$tag.apk"}
   ]}
  ]"""
  var code = 200
  val updates = LedgerUpdates(OkHttpClient.Builder().addInterceptor { chain ->
   val request = chain.request()
   check(request.url.toString() == "https://api.github.com/repos/Mayleaves/KongyeLedger/releases?per_page=50")
   check(request.header("Authorization") == null)
   Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code)
    .message("Fixture").body(catalog.toResponseBody()).build()
  }.build())
  val result = updates.check("0.3.10")
  val history = result.getJSONArray("releases")
  check(result.getInt("comparison") > 0 && history.length() == 2)
  check(history.getJSONObject(0).getString("tag") == tag && history.getJSONObject(0).getBoolean("hasApk"))
  check(!history.getJSONObject(1).getBoolean("hasApk"))
  check(updates.check("0.3.20").getInt("comparison") == 0)
  check(updates.check("0.3.21").getInt("comparison") < 0)
  check(LedgerUpdates.githubUrl("release", "../other") == null)
  check(LedgerUpdates.githubUrl("repository", "") == repo)
  code = 403
  check(runCatching { updates.check("0.3.20") }.exceptionOrNull() is LedgerUpdateException)
 }

 private fun verifyLauncherIcon() {
  val icon = targetContext.packageManager.getApplicationIcon(targetContext.packageName)
  val preview = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888)
  icon.setBounds(0, 0, preview.width, preview.height)
  icon.draw(Canvas(preview))
  for ((x, y) in listOf(0 to 0, 199 to 0, 0 to 199, 199 to 199)) {
   check(preview.getPixel(x, y) == 0xfffde0d9.toInt()) { "Launcher background should cover every corner" }
  }
  targetContext.openFileOutput("launcher-preview.png", Context.MODE_PRIVATE).use { output ->
   check(preview.compress(Bitmap.CompressFormat.PNG, 100, output))
  }
 }

 private fun verifySavedWebDavPassword() {
  val preferences = targetContext.getSharedPreferences("ledger_webdav", Context.MODE_PRIVATE)
  val previous = preferences.all
  val address = "https://example.invalid/dav/"
  val user = "fixture"
  val password = "密码 !\"&42"
  try {
   check(preferences.edit().clear().putString("address", address).putString("user", user).commit())
   val settings = LedgerDavSettings(targetContext)
   check(settings.publicConfig().getString("address") == address && !settings.publicConfig().getBoolean("hasPassword"))
   check(settings.save(settings.account(address, user, password, false)))
   val reopened = LedgerDavSettings(targetContext)
   val config = reopened.publicConfig()
   check(config.length() == 3 && config.getBoolean("hasPassword"))
   check(preferences.getString("encryptedPassword", "").orEmpty().isNotEmpty())
   check(preferences.all.values.none { it.toString().contains(password) })
   check(!Store.get(targetContext).backup().contains("encryptedPassword"))
   check(reopened.account(address.removeSuffix("/"), user, "", true).password == password)
   check(runCatching { reopened.account("https://elsewhere.invalid/dav/", user, "", true) }.isFailure)
   check(runCatching { reopened.account(address, "other", "", true) }.isFailure)
   check(reopened.save(reopened.account(address, user, "updated", false)))
   check(reopened.account(address, user, "", true).password == "updated")
   check(reopened.save(reopened.account(address, user, "", false)))
   check(!reopened.publicConfig().getBoolean("hasPassword"))
  } finally {
   val editor = preferences.edit().clear()
   previous.forEach { (key, value) -> editor.putString(key, value as String) }
   check(editor.commit())
  }
 }

 private fun verifyManualEntry() {
  check(entryAmount("19.90+3.20−1.05") == 2205L)
  check(entryAmount("2+3×4−6÷2") == 1100L)
  check(entryAmount("0.1+0.2") == 30L && entryAmount("1÷8") == 13L)
  check(entryAmount("2.×3") == 600L)
  check(runCatching { entryAmount("1÷0") }.isFailure)
  check(runCatching { entryAmount("1+") }.isFailure)
  check(runCatching { entryAmount("9999999999×2") }.isFailure)
  val store = Store.get(targetContext)
  val previous = store.setting("manualCategories")
  try {
   store.set("manualCategories", "{\"支出\":[\"旧版测试分类\"]}")
   check("旧版测试分类" in store.manualCategories("支出"))
   val expense = "测试出${System.currentTimeMillis()}"
   val income = "测试入${System.currentTimeMillis()}"
   check(store.addManualCategory("支出", " $expense ") == expense)
   check(store.addManualCategory("收入", income) == income)
   check(expense in store.manualCategories("支出") && expense !in store.manualCategories("收入"))
   check(income in store.manualCategories("收入") && income !in store.manualCategories("支出"))
   check(runCatching { store.addManualCategory("支出", expense) }.isFailure)
   check(runCatching { store.addManualCategory("收入", "全部种类") }.isFailure)
   store.changeManualCategory("支出", expense, "up")
   check(store.manualCategories("支出").takeLast(2) == listOf(expense, "旧版测试分类"))
   store.changeManualCategory("支出", "餐饮", "delete")
   check("餐饮" !in store.manualCategories("支出"))
   store.changeManualCategory("收入", income, "up")
   check(store.manualCategories("收入").takeLast(2) == listOf(income, "收入"))
   val backup = store.backup()
   store.set("manualCategories", "{}")
   store.restore(backup)
   check(store.manualCategories("支出").takeLast(2) == listOf(expense, "旧版测试分类"))
   check("餐饮" !in store.manualCategories("支出") && income in store.manualCategories("收入"))
   val row = toWeb(Txn(cents = 1200, merchant = "测试", category = "餐饮"))
       .put("date", "2026-11-21").put("time", "09:08:07")
   val precise = fromWeb(row, null)
   check(toWeb(precise).getString("time") == "09:08:07" && precise.category == "餐饮")
   val withMillis = precise.copy(time = precise.time + 456)
   check(fromWeb(row, withMillis).time == withMillis.time)
   check(toWeb(fromWeb(row.put("time", "09:08"), null)).getString("time") == "09:08:00")
  } finally {
   store.set("manualCategories", previous)
  }
 }

 private fun verifyBudgetPeriods() {
  val store = Store.get(targetContext)
  val date = LocalDate.of(2024, 2, 29)
  val cycle = { day: LocalDate -> day.withDayOfMonth(1) to day.plusMonths(1).withDayOfMonth(1) }
  check(BudgetPeriod.DAY.bounds(date, cycle) == (date to LocalDate.of(2024, 3, 1)))
  check(BudgetPeriod.WEEK.bounds(date, cycle) == (LocalDate.of(2024, 2, 26) to LocalDate.of(2024, 3, 4)))
  check(BudgetPeriod.MONTH.bounds(date, cycle) == (LocalDate.of(2024, 2, 1) to LocalDate.of(2024, 3, 1)))
  check(BudgetPeriod.QUARTER.bounds(date, cycle) == (LocalDate.of(2024, 1, 1) to LocalDate.of(2024, 4, 1)))
  check(BudgetPeriod.YEAR.bounds(date, cycle) == (LocalDate.of(2024, 1, 1) to LocalDate.of(2025, 1, 1)))
  val today = LocalDate.now()
  val todayQuota = "quota:$today"
  val yesterday = today.minusDays(1)
  val exampleDate = LocalDate.of(2026, 11, 20)
  val keys = BudgetPeriod.entries.map { it.key } + listOf(todayQuota,"startDay", "quota:$yesterday")
  val oldSettings = keys.associateWith { store.setting(it) }
  try {
   BudgetPeriod.entries.forEach { store.set(it.key, "") }
   store.set("startDay", "15")
   check(store.budgetLimits().getValue(BudgetPeriod.MONTH) == 300_000L)
   check(store.budgetLimits().getValue(BudgetPeriod.WEEK) == 0L)
   check(BudgetPeriod.MONTH.bounds(LocalDate.of(2024, 3, 1),store::cycle) == (LocalDate.of(2024, 2, 15) to LocalDate.of(2024, 3, 15)))
   val fixture = listOf(
    Txn(cents=1000,merchant="本周",category="餐饮",time=date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()),
    Txn(cents=200,merchant="退款",category="餐饮",direction="退款",time=date.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()),
    Txn(cents=30,merchant="上周",category="餐饮",time=date.minusDays(4).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
   )
   check(store.budgetSpent(date,fixture).getValue(BudgetPeriod.WEEK)==800L)
   check(store.budgetSpent(date,fixture).getValue(BudgetPeriod.QUARTER)==830L)
   store.set("startDay", "1")
   val earlierBill = Txn(cents=2500,merchant="餐饮",category="餐饮",
    time=exampleDate.minusDays(2).atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
   val example = requireNotNull(store.calculateBudgetBasis(exampleDate,listOf(earlierBill)))
   check(example.limit==300000L && example.earlierSpending==2500L && example.daysLeft==11L && example.daily==27045L)
   check(store.calculateBudgetBasis(exampleDate,emptyList())?.daily==27272L)
   store.set(todayQuota, "27045")
   store.set("quota:$yesterday", "22222")
   val days = java.time.temporal.ChronoUnit.DAYS.between(today, today.withDayOfMonth(1).plusMonths(1))
   check(store.quota(today,emptyList())==300000L/days && store.quota(yesterday,emptyList())==22222L)
   val todayBill = earlierBill.copy(time=today.atStartOfDay(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
   check(store.quota(today,listOf(todayBill))==store.quota(today,emptyList()))
   val budgets=BudgetPeriod.entries.associateWith { if(it==BudgetPeriod.DAY)100L else 0L }
   store.setBudgetLimits(budgets)
   check(store.budgetLimits()==budgets && store.quota(LocalDate.now())==100L)
   store.setBudgetLimits(budgets.mapValues { 0L })
   check(store.quota(LocalDate.now())==0L)
  } finally {
   oldSettings.forEach(store::set)
  }
 }

 private fun verifyScreenPayments(ocr: Boolean) {
  val store = Store.get(targetContext)
  store.db.clearAllTables()
  val today = LocalDate.now()
  val now = today.atTime(12, 0).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
  val pkg = "com.tencent.mm"
  val card = "微信支付\n10:21\n微信支付有优惠\n优惠额度\n166元\n10:26\n美团\n使用零钱支付\n￥34.40\n交易详情\n我的账单"
  val payment = ScreenPaymentParser.parse(pkg, card, now) ?: error("Card not recognized")
  check(payment.cents == 3440L && payment.merchant == "美团")
  check(ScreenPaymentParser.parse(pkg, card.replace("￥34.40","34.40").replace("美团","美团美团"), now)?.cents == 3440L)
  check(payment.time == today.atTime(10,26).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
  check(ScreenPaymentParser.parse(pkg, "微信支付\n美团\n使用零钱支付\n￥34.40", now) == null)
  check(ScreenPaymentParser.parse(pkg, "微信支付\n昨天\n10:26\n美团\n使用零钱支付\n￥34.40", now) == null)
  check(ScreenPaymentParser.parse(pkg, card + "\n支付成功\n￥10.00", now) == null)
  val multiple = "微信支付\n测试停车场\n使用零钱支付\n￥4.00\n账单详情\n10:26\n测试小店\n使用零钱支付\n￥54.00\n交易状态\n支付成功，对方已收款\n查看交易详情"
  val visible = ScreenPaymentParser.parsePayments(pkg,multiple,now)
  check(visible.size == 1 && visible.single().cents == 5400L && visible.single().merchant == "测试小店")
  check(visible.single().time == today.atTime(10,26).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
  val dated = multiple.replace("测试停车场", "09:10\n测试停车场")
  check(ScreenPaymentParser.parsePayments(pkg,dated,now).map { it.cents } == listOf(400L,5400L))
  check(ScreenPaymentParser.parsePayments(pkg,dated.replace("09:10","昨天\n09:10"),now).isEmpty())
  check(ScreenPaymentParser.parsePayments(pkg,dated.replace("10:26","23:59"),now).map { it.cents } == listOf(400L))
  check(ScreenPaymentParser.parsePayments(pkg,multiple.replace("￥54.00","￥54.00\n￥60.00"),now).isEmpty())
  check(ScreenPaymentParser.parsePayments("com.example.chat",multiple,now).isEmpty())
  val noisy="21:06\n微信友付\n测试停车场\n使用零钱支付\n¥4.00\n账单详情\n10:26\n测试小店\n|使用零钱支付\n54.00\n交易状态\n支付咸功,对方已收款"
  check(ScreenPaymentParser.parsePayments(pkg,noisy,now).single().cents==5400L)
  check(ScreenPaymentParser.parsePayments(pkg,noisy.replace("零钱","雪钱").replace("测试停车场\n使用","测试停车场\n便用"),now).single().cents==5400L)
  check(ScreenPaymentParser.parsePayments(pkg,"21:06\n微信支付\n测试店\n使用零钱支付\n54.00",now).isEmpty())
  check(ScreenPaymentParser.parse("com.example.chat", card, now) == null)
  val result = ScreenPaymentParser.parse(pkg, "支付成功\n￥12.34\n商户\n测试咖啡", now) ?: error("Payment result not recognized")
  check(result.merchant == "测试咖啡" && result.cents == 1234L)
  val alipay = "com.eg.android.AlipayGphone"
  val meituan = "com.sankuai.meituan"
  val checkout = ScreenPaymentParser.parse(alipay, "美团\n-34.40\n交易成功\n付款方式\n余额宝\n交易时间\n" +
   today.toString() + " 10:26:18\n订单号\n12345678901234", now) ?: error("Alipay detail not recognized")
  check(checkout.merchant == "美团" && checkout.cents == 3440L)
  check(checkout.time == today.atTime(10,26,18).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
  check(ScreenPaymentParser.parse(alipay, "付款成功\n12.3\n收款商户\n测试咖啡店", now)?.cents == 1230L)
  val autoDebit = ScreenPaymentParser.parse(alipay,
   "账单详情\n测试代付\n-22.80\n自动扣款成功\n管理自动扣款\n自动扣款 免密支付\n支付时间\n${today} 10:17:53\n付款方式\n建设银行储蓄卡(0000)\n支付奖励\n立即领取15积分", now)!!
  check(autoDebit.cents == 2280L && autoDebit.merchant == "测试代付")
  check(autoDebit.time == today.atTime(10,17,53).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
  check(ScreenPaymentParser.parse(meituan, "支付成功\n实付金额\n￥23.50\n商家\n测试面馆", now)?.merchant == "测试面馆")
  check(ScreenPaymentParser.parse(meituan, "美团支付\n支付成功\n¥12.34", now)?.merchant == "美团")
  val jd="com.jingdong.app.mall"
  check(ScreenPaymentParser.parse(jd,"支付成功\n实付金额\n￥68.90",now)?.let { it.merchant=="京东" && it.cents==6890L } == true)
  check(ScreenPaymentParser.parse(jd,"待付款\n实付金额\n￥68.90",now)==null)
  check(ScreenPaymentParser.parse(jd,"支付成功后可领取\n￥68.90",now)==null)
  check(ScreenPaymentParser.parse(jd,"退款成功\n￥68.90",now)==null)
  check(ScreenPaymentParser.parse(jd,"支付成功\n￥68.90\n￥30.00",now)==null)
  val meituanDetail = ScreenPaymentParser.parse(meituan,
   "账单详情\n测试面馆\n-64.95\n极速支付成功\n1笔返利待领取\n支付方式\n中国建设银行储蓄卡(0000)\n下单时间\n${LocalDate.now()} 10:26:18\n下单平台\n美团App\n消费场景\n外卖", now)!!
  check(meituanDetail.cents == 6495L && meituanDetail.merchant == "测试面馆")
  check(ScreenPaymentParser.parse(meituan,"测试面馆\n-64.95\n板逮支付成功", now)?.cents == 6495L)
  check(ScreenPaymentParser.parse(meituan,"测试面馆\n-64.95\n未支付成功", now) == null)
  check(ScreenPaymentParser.parse(meituan,"测试面馆\n-64.95\n支付成功后可领取", now) == null)
  val wechatDetail = ScreenPaymentParser.parse(pkg,
   "16688电商平台\n-9.77\n当前状态\n支付成功\n${today} 09:57:55\n支付时间\n商户全称\n测试网络科技有限公司", now)!!
  check(wechatDetail.merchant == "16688电商平台" && wechatDetail.cents == 977L)
  check(wechatDetail.time == today.atTime(9,57,55).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
  val qrDetail=ScreenPaymentParser.parse(pkg,"测试收款人\n目留言\n交易详情\n主页\n-54.00\n扫二维码付款-给测试收款人\n支付成功\n当前状态\n转账时间\n${today.year}年${today.monthValue}月${today.dayOfMonth}日10:26:18",now)!!
  check(qrDetail.merchant=="测试收款人" && qrDetail.time==today.atTime(10,26,18).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli())
  check(qrDetail.timeExplicit)
  check(ScreenPaymentParser.parse(pkg,"测试店\n-54.00\n支付成功\n转账时间\n昨天10:26",now)==null)
  val keys=ScreenCaptureKeys()
  val untimed=ScreenPayment("测试店",5400,now,false)
  val stableKey=keys.forPayments(pkg,listOf(untimed)).single().second
  check(keys.forPayments(pkg,listOf(untimed.copy(time=now+120_000))).single().second==stableKey)
  keys.forPayments(pkg,emptyList())
  check(keys.forPayments(pkg,listOf(untimed.copy(time=now+120_000))).single().second!=stableKey)
  keys.observePackage("com.example.launcher")
  check(keys.forPayments(pkg,listOf(untimed.copy(time=now+240_000))).single().second!=stableKey)
  check(java.time.Instant.ofEpochMilli(meituanDetail.time).atZone(java.time.ZoneId.systemDefault()).toLocalTime().toString() == "10:26:18")
  check(ScreenPaymentParser.parse(meituan, "待付款\n实付金额 ￥23.50\n商家 测试面馆", now) == null)
  check(ScreenPaymentParser.parse(alipay, "退款成功\n¥12.34\n商户\n测试店", now) == null)
  check(ScreenPaymentParser.parse(alipay, "交易成功\n￥12.34\n￥18.90\n商户\n测试店", now) == null)
  check(ScreenPaymentParser.parse(alipay, "交易成功\n￥12.34\n商户\n测试店\n交易时间\n昨天10:26", now) == null)
  val key = "screen-fixture"
  val item = store.ingest("screen", pkg, "屏幕识别", payment.json().toString(), payment.time, key)!!
  check(item.status == "待确认" && item.cents == 3440L)
  check(store.ingest("screen", pkg, "屏幕识别", payment.json().put("time",payment.time+1000).toString(), payment.time+1000,key) == null)
  store.ingest("notification",pkg,"微信支付","向美团支付34.40元",payment.time+1000,"fixture-wx")
  check(store.txns().size == 1 && store.txns().single().events.size == 2)
  store.db.clearAllTables()
  val sameCard=qrDetail.copy(merchant="8测试收款人",time=qrDetail.time/60_000*60_000,kind="wechat-card")
  val cardKey=keys.forPayments(pkg,listOf(sameCard)).single().second
  val detailKey=keys.forPayments(pkg,listOf(qrDetail)).single().second
  store.ingest("screen",pkg,"屏幕识别",sameCard.json().toString(),sameCard.time,cardKey)
  store.ingest("screen",pkg,"屏幕识别",qrDetail.json().toString(),qrDetail.time,detailKey)
  check(store.txns().size==1 && store.txns().single().events.size==2)
  check(store.txns().single().merchant=="测试收款人" && store.txns().single().time==qrDetail.time)
  check(store.ingest("screen",pkg,"屏幕识别",qrDetail.json().toString(),qrDetail.time,detailKey)==null)
  val laterDetail=qrDetail.copy(time=qrDetail.time+1000)
  store.ingest("screen",pkg,"屏幕识别",laterDetail.json().toString(),laterDetail.time,keys.forPayments(pkg,listOf(laterDetail)).single().second)
  check(store.txns().size==2) { "Two separately timed detail payments must remain separate" }
  store.db.clearAllTables()
  store.ingest("screen",pkg,"屏幕识别",qrDetail.json().toString(),qrDetail.time,detailKey)
  store.ingest("screen",pkg,"屏幕识别",sameCard.json().toString(),sameCard.time,cardKey)
  check(store.txns().size==1 && store.txns().single().merchant=="测试收款人" && store.txns().single().time==qrDetail.time)
  if (ocr) {
   val file=java.io.File(targetContext.getExternalFilesDir(null),"screen-fixture.png")
   val bitmap=android.graphics.BitmapFactory.decodeFile(file.absolutePath) ?: error("Missing screenshot fixture")
   val recognizer=com.google.mlkit.vision.text.TextRecognition.getClient(
    com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions.Builder().build())
   try {
    val text=com.google.android.gms.tasks.Tasks.await(recognizer.process(
     com.google.mlkit.vision.common.InputImage.fromBitmap(bitmap,0)),30,java.util.concurrent.TimeUnit.SECONDS)
    val lines=text.textBlocks.flatMap{it.lines}.sortedWith(compareBy({it.boundingBox?.top?:0},{it.boundingBox?.left?:0})).joinToString("\n"){it.text}
    val found=ScreenPaymentParser.parse(pkg,lines,now) ?: error("Payment card could not be recognized from screenshot")
    check(found.cents==3440L && found.merchant=="美团")
   }finally{recognizer.close();bitmap.recycle()}
  }
 }

 private fun verifyShoppingPayments() {
  val context = targetContext
  val store = Store.get(context)
  store.db.clearAllTables()
  store.set("autoGuard", "true")
  store.set("notifications", "true")
  shoppingPaymentApps.keys.forEach { store.set("channel:$it", "true") }
  val time = System.currentTimeMillis()
  fun notice(channel: String, id: Int, title: String, body: String, expanded: Boolean = false): StatusBarNotification {
   val pkg = paymentNotificationChannels.getValue(channel)
   val builder = Notification.Builder(context, "fixture").setContentTitle(title)
   if (expanded) builder.setStyle(Notification.InboxStyle().addLine(body))
   else builder.setContentText(body)
   return StatusBarNotification(pkg, pkg, id, null, Process.myUid(), Process.myPid(), 0,
    builder.build(), Process.myUserHandle(), time)
  }
  val douyin = notice("douyin", 1, "订单支付成功", "店铺：测试好物；实付金额 ￥23.50，原价 ￥30.00")
  val xianyu = notice("xianyu", 2, "你已付款", "卖家：测试二手店，48.00元，运费 5.00元", expanded = true)
  val alibaba = notice("alibaba", 3, "1688 付款成功", "交易金额：￥108.40")
  listOf(douyin, xianyu, alibaba).forEach { check(capturePaymentNotification(store, it)) }
  val txns = store.txns().associateBy { it.cents }
  check(txns.keys == setOf(2350L, 4800L, 10840L))
  check(txns.values.all { it.direction == "支出" && it.source == "自动" && it.category == "购物" })
  check(txns.getValue(2350L).merchant == "测试好物" && txns.getValue(2350L).status == "已入账")
  check(txns.getValue(4800L).merchant == "测试二手店" && txns.getValue(4800L).status == "已入账")
  check(txns.getValue(10840L).merchant == "阿里巴巴" && txns.getValue(10840L).status == "待确认")
  check(!capturePaymentNotification(store, douyin))
  val ignored = listOf(
   notice("douyin", 4, "抖音商城", "付款成功后可参与抽奖，奖品价值 ¥89.00"),
   notice("xianyu", 5, "订单待付款", "实付金额：￥40.00，请付款"),
   notice("alibaba", 6, "退款成功", "订单已付款 ￥50.00，退款金额 ￥50.00"),
   notice("xianyu", 7, "卖家发货了", "订单金额 ¥12.00"),
   notice("douyin", 8, "付款成功", "订单金额属于两个订单，分别是 ￥10.00 和 ￥20.00"),
   notice("douyin", 11, "抖音", "付款成功 2026年11月24日 12:10")
  )
  check(ignored.none { capturePaymentNotification(store, it) })
  check(store.rows("RawEvent").size == 5) { "Shopping promos and routine notifications must not be stored" }
  check(capturePaymentNotification(store, notice("meituan", 12, "支付成功", "商家：测试面馆，实付 ￥26.80")))
  check(store.txns().single { it.cents == 2680L }.category == "餐饮")
  store.set("channel:" + paymentNotificationChannels.getValue("douyin"), "false")
  check(!capturePaymentNotification(store, notice("douyin", 9, "付款成功", "付款金额 ￥11.20")))
  store.set("autoGuard", "false")
  check(!capturePaymentNotification(store, notice("alibaba", 10, "付款成功", "付款金额 ￥13.20")))
  check(store.txns().size == 4)
  store.set("autoGuard", "true")
  val jd=notice("jd",20,"订单支付成功","商家：测试京东店；实付金额 ￥68.90，原价 ￥88.00")
  check(capturePaymentNotification(store,jd))
  check(!capturePaymentNotification(store,jd))
  check(store.txns().single { it.cents==6890L }.let { it.merchant=="测试京东店" && it.category=="购物" })
  check(!capturePaymentNotification(store,notice("jd",21,"京东","支付成功后可抽奖，价值￥100.00")))
  check(!capturePaymentNotification(store,notice("jd",22,"订单待付款","付款金额 ￥25.00")))
  store.set("channel:"+paymentNotificationChannels.getValue("jd"),"false")
  check(!capturePaymentNotification(store,notice("jd",23,"支付成功","付款金额 ￥25.00")))
 }

 private fun verifyAlipayExpensePoints() {
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  val pkg="com.eg.android.AlipayGphone"
  val time=System.currentTimeMillis()
  val body="你有一笔10.29元的支出，点击领取10个支付宝积分。"
  val raw=JSONObject().put("id","expense-points-fixture").put("source","notification").put("sender",pkg)
   .put("title","交易提醒").put("body",body).put("time",time)
  val parser=LedgerParser(targetContext.assets.open("parser.json").bufferedReader().use { it.readText() })
  val tails=listOf("","，点此查看详情。","，点击查看账单详情！","，点击领取10个支付宝积分。","，点此领取 200 个支付宝积分>")
  tails.forEach { tail ->
   val item=parser.parse(JSONObject(raw.toString()).put("body","你有一笔10.29元的支出$tail")).transaction!!
   check(item.cents==1029L && item.direction=="支出" && item.time==time && item.merchant=="待确认商户")
   val refund=parser.parse(JSONObject(raw.toString()).put("title","退款提醒").put("body","你收到一笔10.29元退款$tail")).transaction!!
   check(refund.cents==1029L && refund.direction=="退款")
   val debit=parser.parse(JSONObject(raw.toString()).put("body","你在测试商家有一笔10.29元的免密／自动扣款支付$tail")).transaction!!
   check(debit.cents==1029L && debit.direction=="支出" && debit.merchant=="测试商家")
  }
  listOf(body.replace("10.29","0.00"),body.replace("10.29","10.291"),body.replace("支出，","支出待确认，"),
   body.replace("支出，","支出失败，"),body.replace("支出，","优惠，"),body+"另有20.00元",body.replace("10个支付宝积分","10元优惠"),
   body.replace("你有一笔","你将有一笔")).forEach {
   check(parser.parse(JSONObject(raw.toString()).put("body",it)).transaction==null) { "Invalid expense notice accepted" }
  }
  check(parser.parse(JSONObject(raw.toString()).put("sender","com.example.chat")).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("title","优惠提醒")).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("source","sms")).transaction==null)
  val shared=JSONObject(raw.toString()).put("title","小荷包「测试的小荷包」资金变动").put("body","测试用户支付了10.29元，点击查看详情>")
  check(parser.parse(shared).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("title","进度提醒").put("body","提现到中国民生银行(0000)已成功，点此查看详情。")).transaction==null)
  mapOf("autoGuard" to "true","notifications" to "true","reminders" to "false","channel:$pkg" to "true").forEach(store::set)
  fun notice(id:Int,title:String="交易提醒",text:String=body)=StatusBarNotification(pkg,pkg,id,null,Process.myUid(),Process.myPid(),0,
   Notification.Builder(targetContext,"fixture").setContentTitle(title).setContentText(text).build(),Process.myUserHandle(),time)
  val firstNotice=notice(1029)
  val previousRules=store.setting("parserRules")
  try {
   store.set("parserRules","""[{"source":"notification","senders":["com.example.other"],"keywords":[],"amount":"(\\d+)","merchant":"(.*)"}]""")
   check(!capturePaymentNotification(store,firstNotice))
   check(store.rows("RawEvent").single().optString("status")=="未识别")
   store.set("parserRules","")
   store.set("channel:$pkg","false")
   check(store.recoverAlipayNotices()==0)
   store.set("channel:$pkg","true")
   store.set("autoGuard","false")
   check(store.recoverAlipayNotices()==0)
   store.set("autoGuard","true")
   check(store.recoverAlipayNotices()==1)
   val item=store.txns().single()
   check(item.cents==1029L && item.time==time && item.direction=="支出" && item.status=="待确认")
   check(store.recoverAlipayNotices()==0 && !capturePaymentNotification(store,firstNotice))
   check(!capturePaymentNotification(store,notice(1030,shared.getString("title"),shared.getString("body"))))
   check(store.txns().size==1)
   check(capturePaymentNotification(store,notice(1031)))
   check(store.txns().size==2 && store.txns().all { it.cents==1029L })
  } finally { store.set("parserRules",previousRules) }
 }

 private fun verifyAlipayRedPacket() {
  val pkg="com.eg.android.AlipayGphone"
  val now=System.currentTimeMillis()
  val page="测试好友发的红包\n好运满满，幸运之星\n10.00元\n领取成功，已存入余额〉\n红包答谢\n表情答谢\n0.01元\n发红包\n加个鸡腿\n0.07元\n0.04元\n查看红包记录"
  val found=ScreenPaymentParser.parse(pkg,page,now) ?: error("Received red packet not recognized")
  check(found.cents==1000L && found.merchant=="测试好友" && found.direction=="收入" && found.kind=="alipay-redpacket" && !found.timeExplicit)
  check(ScreenPaymentParser.parse(pkg,page.replace("10.00元","10.00\n元"),now)?.cents==1000L)
  check(ScreenPaymentParser.parse(pkg,page.replace("余额","余颜"),now)?.cents==1000L)
  check(ScreenPaymentParser.parse(pkg,page.replace("领取成功，已存入余额〉","待领取"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("领取成功，已存入余额〉","红包已被领完"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("领取成功，已存入余额〉","红包已过期"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("10.00元","10.00元\n20.00元"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("10.00元","0.00元"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("10.00元","10.001元"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("测试好友发的红包","口令红包"),now)==null)
  check(ScreenPaymentParser.parse("com.taobao.taobao",page,now)==null)
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  val keys=ScreenCaptureKeys()
  val key=keys.forPayments(pkg,listOf(found)).single().second
  val item=store.ingest("screen",pkg,"屏幕识别",found.json().toString(),now,key)!!
  check(item.direction=="收入" && item.category=="红包" && item.cents==1000L && item.status=="待确认")
  val later=found.copy(time=now+120_000)
  keys.forPayments(pkg,emptyList())
  check(keys.forPayments(pkg,listOf(later)).single().second==key)
  check(store.ingest("screen",pkg,"屏幕识别",later.json().toString(),later.time,key)==null && store.txns().size==1)
 }

 private fun verifyTaobaoOrder() {
  val pkg="com.taobao.taobao"
  val day=LocalDate.now()
  val now=day.atTime(23,40).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
  val stamp=day.atTime(23,15,7).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
  val serial="2026120100000000000000001"
  val page="待发货\n天猫测试电子旗舰店 >\n测试商品\n¥4.42\n商品总价\n¥9.86\n店铺优惠\n-¥0.99\n平台优惠\n-¥0.02\n实付款\n共减¥1.01\n优惠解析\n¥8.85\n付款时间\n$day 23:15:07\n创建时间\n$day 23:15:01\n支付宝交易号\n$serial"
  val payment=ScreenPaymentParser.parse(pkg,page,now) ?: error("Paid Taobao order was not recognized")
  check(payment.cents==885L && payment.merchant=="测试电子旗舰店" && payment.time==stamp && payment.serial==serial)
  check(ScreenPaymentParser.parse(pkg,page.replace("实付款\n共减¥1.01\n优惠解析\n¥8.85","实付款 共减¥1.01 优惠解析 ¥8.85"),now)?.cents==885L)
  val reverse=page.replace("实付款\n共减¥1.01\n优惠解析\n¥8.85","¥8.85 ^\n实付款 共减¥1.01 优惠解析>")
  check(ScreenPaymentParser.parse(pkg,reverse,now)?.cents==885L)
  check(ScreenPaymentParser.parse(pkg,reverse.replace("¥8.85 ^","商品总价\n¥9.86"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("实付款\n共减¥1.01\n优惠解析\n¥8.85","商品总价\n¥9.86\n实付款"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("付款时间\n$day 23:15:07\n",""),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("待发货","待付款"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("待发货","退款成功"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("¥8.85","¥8.85\n¥9.99"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("付款时间","创建时间"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("$serial",""),now)==null)
  check(ScreenPaymentParser.parse(pkg,page.replace("23:15:07","23:59:59"),now)==null)
  check(ScreenPaymentParser.parse(pkg,page+"\n实付款\n¥9.99",now)==null)
  check(ScreenPaymentParser.parse("com.example.shop",page,now)==null)
  val keys=ScreenCaptureKeys()
  val key=keys.forPayments(pkg,listOf(payment)).single().second
  check(keys.forPayments(pkg,listOf(payment.copy(merchant="淘宝",time=now))).single().second==key)
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  val first=store.ingest("screen",pkg,"屏幕识别",payment.json().toString(),payment.time,key)!!
  check(first.status=="待确认" && first.serial==serial && first.cents==885L && first.time==stamp)
  check(store.ingest("screen",pkg,"屏幕识别",payment.json().toString(),payment.time,key)==null)
  val second=payment.copy(serial="2026120100000000000000002")
  val secondKey=keys.forPayments(pkg,listOf(second)).single().second
  check(secondKey!=key)
  store.ingest("screen",pkg,"屏幕识别",second.json().toString(),second.time,secondKey)
  check(store.txns().size==2)
  check(ScreenPaymentParser.parse(pkg,"支付成功\n付款金额 ¥12.34",now)?.cents==1234L)
 }

 private fun verifyAlipayDebit() {
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  val pkg="com.eg.android.AlipayGphone"
  val merchant="测试出行旅游有限公司"
  val body="你在${merchant}有一笔11.81元的免密/自动扣款支付，点击领取10个支付宝积分。"
  val time=System.currentTimeMillis()
  val raw=JSONObject().put("id","alipay-debit-fixture").put("source","notification").put("sender",pkg)
   .put("title","交易提醒").put("body",body).put("time",time)
  val parser=LedgerParser(targetContext.assets.open("parser.json").bufferedReader().use { it.readText() })
  val parsed=parser.parse(raw).transaction ?: error("Actual automatic debit format was not recognized")
  check(parsed.cents==1181L && parsed.direction=="支出" && parsed.merchant==merchant && parsed.time==time)
  listOf("免密","自动扣款","免密/自动扣款").forEach { kind ->
   check(parser.parse(JSONObject(raw.toString()).put("body",body.replace("免密/自动扣款",kind))).transaction?.cents==1181L)
  }
  listOf(body.replace("11.81","0.00"),body.replace("11.81","11.811"),body.replace("支付，","支付失败，"),
   body.replace("支付，","支付待完成，"),body.replace("支付，","支付后，"),body+"另有12.00元",
   body.replace("10个支付宝积分","10元优惠"),body.replace("有一笔","将有一笔"),body.replace("免密/自动扣款支付","退款成功")).forEach {
    check(parser.parse(JSONObject(raw.toString()).put("body",it)).transaction==null) { "Unsafe debit variant accepted: $it" }
   }
  check(parser.parse(JSONObject(raw.toString()).put("sender","com.example.chat")).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("title","优惠提醒")).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("source","sms")).transaction==null)
  mapOf("autoGuard" to "true","notifications" to "true","reminders" to "false","channel:$pkg" to "true").forEach(store::set)
  val notice=StatusBarNotification(pkg,pkg,1181,null,Process.myUid(),Process.myPid(),0,
   Notification.Builder(targetContext,"fixture").setContentTitle("交易提醒").setContentText(body).build(),Process.myUserHandle(),time)
  val previousRules=store.setting("parserRules")
  try {
   store.set("parserRules","""[{"source":"notification","senders":["com.example.other"],"keywords":[],"amount":"(\\d+)","merchant":"(.*)"}]""")
   check(!capturePaymentNotification(store,notice))
   check(store.rows("RawEvent").single().optString("status")=="未识别")
   store.set("parserRules","")
   store.set("channel:$pkg","false")
   check(store.recoverAlipayNotices()==0)
   store.set("channel:$pkg","true")
   check(store.recoverAlipayNotices()==1)
   check(store.txns().single().let { it.cents==1181L && it.merchant==merchant && it.direction=="支出" && it.time==time })
   check(store.recoverAlipayNotices()==0 && !capturePaymentNotification(store,notice))
   check(store.txns().size==1)
   val later=StatusBarNotification(pkg,pkg,1182,null,Process.myUid(),Process.myPid(),0,notice.notification,Process.myUserHandle(),time+2000)
   check(capturePaymentNotification(store,later) && store.txns().size==2)
  } finally { store.set("parserRules",previousRules) }
 }

 private fun verifyAlipayRefund() {
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  val pkg="com.eg.android.AlipayGphone"
  mapOf("autoGuard" to "true","notifications" to "true","reminders" to "false","channel:$pkg" to "true").forEach(store::set)
  val time=System.currentTimeMillis()
  val body="你收到一笔24.86元退款，点此查看账单详情！"
  val raw=JSONObject().put("id","refund-fixture").put("source","notification").put("sender",pkg)
   .put("title","退款提醒").put("body",body).put("time",time)
  val parser=LedgerParser(targetContext.assets.open("parser.json").bufferedReader().use { it.readText() })
  val parsed=parser.parse(raw).transaction ?: error("Actual refund notice was not recognized")
  check(parsed.cents==2486L && parsed.direction=="退款" && parsed.time==time && parsed.merchant=="待确认商户")
  listOf(body.replace("24.86","0.00"),body.replace("24.86","24.861"),body.replace("退款，","退款处理中，"),
   body.replace("退款，","退款失败，"),body.replace("元退款","元优惠"),body+"另有25.00元").forEach {
    check(parser.parse(JSONObject(raw.toString()).put("body",it)).transaction==null)
   }
  check(parser.parse(JSONObject(raw.toString()).put("sender","com.example.chat")).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("title","优惠提醒")).transaction==null)
  check(parser.parse(JSONObject(raw.toString()).put("source","sms")).transaction==null)
  val notice=StatusBarNotification(pkg,pkg,2486,null,Process.myUid(),Process.myPid(),0,
   Notification.Builder(targetContext,"fixture").setContentTitle("退款提醒").setContentText(body).build(),Process.myUserHandle(),time)
  val previousRules=store.setting("parserRules")
  try {
   store.set("parserRules","""[{"source":"notification","senders":["com.example.other"],"keywords":[],"amount":"(\\d+)","merchant":"(.*)"}]""")
   check(!capturePaymentNotification(store,notice))
   check(store.rows("RawEvent").single().optString("status")=="未识别")
   store.set("parserRules","")
   store.set("channel:$pkg","false")
   check(store.recoverAlipayNotices()==0)
   store.set("channel:$pkg","true")
   check(store.recoverAlipayNotices()==1)
   val refund=store.txns().single()
   check(refund.direction=="退款" && refund.cents==2486L && refund.status=="待确认" && refund.refundOf.isBlank())
   check(store.recoverAlipayNotices()==0)
   check(!capturePaymentNotification(store,notice) && store.txns().size==1)
   store.save(Txn(cents=5400,merchant="测试原消费",category="其他",time=time-120_000))
   check(store.spent(day(time))==2914L)
  } finally { store.set("parserRules",previousRules) }
 }

 private fun verifyAlipayNotice() {
  val store = Store.get(targetContext)
  store.db.clearAllTables()
  val pkg = "com.eg.android.AlipayGphone"
  mapOf("autoGuard" to "true", "notifications" to "true", "channel:$pkg" to "true", "reminders" to "false").forEach(store::set)
  val time = System.currentTimeMillis()
  val body = "你有一笔14.00元的支出，点此查看详情。"
  val raw = JSONObject().put("id", "alipay-old-fixture").put("source", "notification").put("sender", pkg)
   .put("title", "交易提醒").put("body", body).put("time", time).put("status", "未识别")
  val parser = LedgerParser(targetContext.assets.open("parser.json").bufferedReader().use { it.readText() })
  val parsed = parser.parse(raw).transaction ?: error("Actual Alipay notice was not recognized")
  check(parsed.cents == 1400L && parsed.direction == "支出" && parsed.time == time && parsed.merchant == "待确认商户")
  listOf("你有一笔0.00元的支出，点此查看详情。", "你有一笔14.001元的支出，点此查看详情。",
   "你有一笔14.00元的支出待支付，点此查看详情。", "你有一笔14.00元的优惠，点此查看详情。",
   "你有一笔14.00元的支出，点此查看详情。另有15.00元").forEach {
   check(parser.parse(JSONObject(raw.toString()).put("body", it)).transaction == null)
  }
  check(parser.parse(JSONObject(raw.toString()).put("sender", "com.example.chat")).transaction == null)
  check(parser.parse(JSONObject(raw.toString()).put("title", "优惠提醒")).transaction == null)
  check(parser.parse(JSONObject(raw.toString()).put("source", "sms")).transaction == null)
  store.put("RawEvent", raw.getString("id"), raw)
  store.set("channel:$pkg", "false")
  check(store.recoverAlipayNotices() == 0)
  store.set("channel:$pkg", "true")
  check(store.recoverAlipayNotices() == 1)
  val recovered = store.txns().single()
  check(recovered.cents == 1400L && recovered.status == "待确认" && recovered.events == listOf(raw.getString("id")))
  check(store.recoverAlipayNotices() == 0 && store.txns().size == 1)
  val notice = StatusBarNotification(pkg, pkg, 14, null, Process.myUid(), Process.myPid(), 0,
   Notification.Builder(targetContext, "fixture").setContentTitle("交易提醒").setContentText(body).build(),
   Process.myUserHandle(), time + 300_000)
  check(capturePaymentNotification(store, notice))
  check(!capturePaymentNotification(store, notice))
  check(store.txns().size == 2 && store.txns().all { it.cents == 1400L && it.status == "待确认" })
 }

 private fun verifyAlipayDetail() {
  val store=Store.get(targetContext)
  val pkg="com.eg.android.AlipayGphone"
  val now=System.currentTimeMillis()
  val paid=LocalDate.now().minusDays(1).atTime(23,35,17).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
  store.set("screenRecognition","true")
  fun notice(key:String,time:Long=paid+16_000)=store.ingest("notification",pkg,"交易提醒","你有一笔14.00元的支出，点此查看详情。",time,key)!!
  val detail=ScreenPaymentParser.parse(pkg,"账单详情\n测试交易对象\n-14.00\n自动扣款成功\n管理自动扣款\n自动扣款 免密支付\n支付时间\n${LocalDate.now().minusDays(1)} 23:35:17\n付款方式\n建设银行储蓄卡(0000)",now)!!
  check(detail.cents==1400L && detail.time==paid && detail.merchant=="测试交易对象")
  store.db.clearAllTables()
  val original=notice("notice-first")
  val merged=store.ingest("screen",pkg,"屏幕识别",detail.json().toString(),paid,"detail-first")!!
  check(merged.id==original.id && store.txns().size==1 && merged.events.size==2)
  check(merged.merchant==detail.merchant && merged.time==paid && merged.status=="待确认")
  check(store.recoverAlipayDetails()==0 && store.txns().size==1)
  store.db.clearAllTables()
  notice("too-far",paid+61_000)
  store.ingest("screen",pkg,"屏幕识别",detail.json().toString(),paid,"far-detail")!!
  check(store.txns().size==2 && store.recoverAlipayDetails()==0)
  store.db.clearAllTables()
  notice("ambiguous-1")
  notice("ambiguous-2",paid+20_000)
  store.ingest("screen",pkg,"屏幕识别",detail.json().toString(),paid,"ambiguous-detail")!!
  check(store.txns().size==3 && store.recoverAlipayDetails()==0)
  store.db.clearAllTables()
  val historical=notice("old-notice")
  val raw=JSONObject().put("id","old-screen").put("source","screen").put("sender",pkg)
   .put("body",detail.json().toString()).put("time",paid).put("status","待确认")
  val duplicate=Txn(cents=1400,merchant=detail.merchant,category="其他",time=paid,source="自动",status="待确认",events=mutableListOf("old-screen"))
  store.put("RawEvent","old-screen",raw)
  store.put("Txn",duplicate.id,duplicate.json())
  check(store.recoverAlipayDetails()==1)
  val recovered=store.txns().single()
  check(recovered.id==historical.id && recovered.merchant==detail.merchant && recovered.time==paid && recovered.events.size==2)
  check(store.recoverAlipayDetails()==0 && store.rows("RawEvent").size==2)
 }

 private fun verifyNotificationListener() {
  val context = targetContext
  check(notificationAccess(context)) { "Enable notification access for the isolated QA package first" }
  val store = Store.get(context)
  val manager = context.getSystemService(NotificationManager::class.java)
  check(manager.areNotificationsEnabled()) { "Enable notifications for the isolated QA package first" }
  val channels = listOf("com.tencent.mm", "com.eg.android.AlipayGphone", "com.unionpay")
  val options = mapOf(
   "autoGuard" to "true", "notifications" to "true", "sms" to "false", "packages" to context.packageName,
   "reminders" to "false"
  ) + channels.associate { "channel:$it" to "false" }
  val previous = options.keys.associateWith { key -> store.setting(key, if (key == "packages") "" else "true") }
  val merchant = "瑞幸联调${SystemClock.elapsedRealtime()}"
  val channelId = "ledger-qa-listener"
  val notificationId = 40241
  try {
   options.forEach(store::set)
   manager.createNotificationChannel(NotificationChannel(channelId, "账本联调测试", NotificationManager.IMPORTANCE_LOW))
   PaymentListener.requestConnection(context)
   awaitCondition("Android did not connect PaymentListener") { PaymentListener.connected }
   if (Build.VERSION.SDK_INT >= 34) {
    NotificationListenerService.requestUnbind(paymentListenerComponent(context))
    awaitCondition("Android did not disconnect PaymentListener") { !PaymentListener.connected }
    check(notificationAccess(context)) { "The system should keep notification permission while disconnected" }
    manager.notify(notificationId+1, Notification.Builder(context,channelId).setSmallIcon(R.drawable.ic_launcher)
     .setContentTitle("支付成功").setContentText("向${merchant}补查支付56.78元").build())
    awaitCondition("Listener did not reconnect automatically") { PaymentListener.connected }
    awaitCondition("Notification posted during disconnection was not caught up") { store.txns().any { it.merchant == merchant+"补查" } }
   }
   check(runBlocking { PaymentListener.reconnect(context) }) { "The listener did not reconnect" }
   manager.createNotificationChannel(NotificationChannel(channelId, "账本联调测试", NotificationManager.IMPORTANCE_LOW))
   manager.notify(notificationId, Notification.Builder(context, channelId)
    .setSmallIcon(R.drawable.ic_launcher)
    .setContentTitle("支付成功")
    .setContentText("向${merchant}支付12.34元")
    .build())
   awaitCondition("No transaction was saved from the Android notification") { store.txns().any { it.merchant == merchant } }
   val txn = store.txns().single { it.merchant == merchant }
   check(txn.cents == 1234L && txn.direction == "支出" && txn.category == "餐饮")
   check(txn.source == "自动" && txn.status == "已入账" && txn.events.size == 1)
   val event = store.rows("RawEvent").single { it.optString("id") == txn.events.single() }
   check(event.optString("sender") == context.packageName && event.optString("source") == "notification")
   check(runBlocking { PaymentListener.checkTodaysNotifications(context) } == 0) { "Scanning active notifications must not duplicate a saved payment" }
  } finally {
   manager.cancel(notificationId)
   manager.cancel(notificationId+1)
   manager.deleteNotificationChannel(channelId)
   store.txns().filter { it.merchant == merchant || it.merchant == merchant+"补查" }.forEach { item ->
    item.events.forEach(store::delete)
    store.delete(item.id)
   }
   previous.forEach(store::set)
  }
 }

 private fun verifyAutomaticScreenCapture() {
  val store=Store.get(targetContext)
  store.db.clearAllTables()
  mapOf("autoGuard" to "true", "screenRecognition" to "true", "reminders" to "false",
   "channel:com.eg.android.AlipayGphone" to "true").forEach(store::set)
  awaitCondition("QA accessibility service must be enabled first") { PaymentScreenService.connected }
  val paidAt=System.currentTimeMillis()-2_000
  targetContext.startActivity(Intent().setComponent(android.content.ComponentName(
   "com.eg.android.AlipayGphone","com.eg.android.AlipayGphone.CaptureFixtureActivity"))
   .putExtra("paidAt",paidAt).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
  awaitCondition("Payment was not automatically captured from the visible result page",60_000) {
   store.txns().any { it.cents==1234L && it.merchant=="自动采集测试咖啡" }
  }
  val item=store.txns().single()
  check(item.source=="自动" && item.status=="待确认" && kotlin.math.abs(item.time-paidAt)<1_000)
  check(store.rows("RawEvent").single().optString("source")=="screen")
  SystemClock.sleep(6_000)
  check(store.txns().size==1)
 }

 private fun verifyRecentTasks() {
  val context=targetContext
  val setting=LedgerRecentTasks(context)
  val previous=setting.hidden
  val store=Store.get(context)
  val auto=store.setting("autoGuard","true")
  val manager=context.getSystemService(android.app.ActivityManager::class.java)
  fun excluded()=manager.appTasks.isNotEmpty() && manager.appTasks.all {
   (it.taskInfo?.baseIntent?.flags ?: 0) and Intent.FLAG_ACTIVITY_EXCLUDE_FROM_RECENTS!=0
  }
  try {
   context.startActivity(Intent(context,MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
   awaitCondition("QA activity task was not created") { manager.appTasks.isNotEmpty() }
   runOnMainSync { setting.setHidden(true) }
   check(excluded() && LedgerRecentTasks(context).hidden)
   runOnMainSync { LedgerRecentTasks(context).applySaved() }
   check(excluded())
   runOnMainSync { setting.setHidden(false) }
   check(!excluded() && !LedgerRecentTasks(context).hidden)
   check(store.setting("autoGuard","true")==auto)
  } finally { runOnMainSync { setting.setHidden(previous) } }
 }

 private fun verifyStopNotice() {
  val store=Store.get(targetContext)
  val keys=listOf("collectorStopAt","collectorStopDismissedAt","collectorStopReason","autoGuard")
  val previous=keys.associateWith { store.setting(it) }
  val now=System.currentTimeMillis()
  try {
   store.set("autoGuard","true")
   store.set("collectorStopDismissedAt", "0")
   store.updateCollectorStopNotice(now-1_000,false,now)
   check(store.setting("collectorStopReason").isNotBlank())
   store.updateCollectorStopNotice(now-1_000,true,now)
   check(store.setting("collectorStopReason").isBlank())
   store.updateCollectorStopNotice(now-1_000,false,now)
   check(store.setting("collectorStopReason").isBlank())
   store.updateCollectorStopNotice(now-500,false,now)
   check(store.setting("collectorStopReason").isNotBlank())
   store.dismissCollectorStopNotice()
   store.updateCollectorStopNotice(now-500,false,now)
   check(store.setting("collectorStopReason").isBlank())
   store.updateCollectorStopNotice(now-100,false,now)
   check(store.setting("collectorStopReason").isNotBlank())
   store.set("autoGuard","false")
   store.updateCollectorStopNotice(now-100,false,now)
   check(store.setting("collectorStopReason").isBlank())
   store.set("autoGuard","true")
   store.updateCollectorStopNotice(now-25L*60*60*1000,false,now)
   check(store.setting("collectorStopReason").isBlank())
  } finally { previous.forEach(store::set) }
 }

 private fun verifyCaptureNotifications() {
  val context=targetContext
  val store=Store.get(context)
  val previous=listOf("autoGuard","reminders").associateWith { store.setting(it,"true") }
  val manager=context.getSystemService(NotificationManager::class.java)
  val unique="notice-${SystemClock.elapsedRealtime()}"
  try {
   store.set("autoGuard","true")
   store.set("reminders","true")
   manager.createNotificationChannel(NotificationChannel("legacy-guard-test","legacy",NotificationManager.IMPORTANCE_LOW))
   manager.notify(21,Notification.Builder(context,"legacy-guard-test").setSmallIcon(R.drawable.ic_launcher).setContentTitle("legacy guard").build())
   LedgerCaptureMonitor.refresh(context)
   awaitCondition("Legacy standing notification was not removed") { manager.activeNotifications.none { it.id==21 } }
   val now=System.currentTimeMillis()
   val saved=store.ingest("notification","com.tencent.mm","微信支付","向瑞幸支付87.65元",now,unique)!!
   check(saved.status=="已入账")
   awaitCondition("A directly saved payment should notify") { manager.activeNotifications.any { it.id==18 } }
   val firstPost=manager.activeNotifications.single { it.id==18 }.postTime
   check(store.ingest("notification","com.tencent.mm","微信支付","向瑞幸支付87.65元",now,unique)==null)
   SystemClock.sleep(300)
   check(manager.activeNotifications.single { it.id==18 }.postTime==firstPost)
   val pending=store.ingest("notification","com.eg.android.AlipayGphone","交易提醒","你有一笔14.00元的支出，点此查看详情。",now,unique+"-pending")!!
   check(pending.status=="待确认")
   awaitCondition("A pending captured payment should notify") { manager.activeNotifications.any { it.id==11 } }
   check(manager.activeNotifications.none { it.id==21 })
  } finally {
   store.rows("RawEvent").filter { it.optString("key").startsWith(unique) }.forEach { event ->
    store.txns().filter { event.getString("id") in it.events }.forEach { store.delete(it.id) }
    store.delete(event.getString("id"))
   }
   manager.cancel(18);manager.cancel(11);manager.cancel(21)
   manager.deleteNotificationChannel("legacy-guard-test")
   previous.forEach(store::set)
   LedgerCaptureMonitor.refresh(context)
  }
 }

 private fun awaitCondition(message: String, timeout:Long=15_000, condition: () -> Boolean) {
  val deadline = SystemClock.elapsedRealtime() + timeout
  while (!condition()) {
   check(SystemClock.elapsedRealtime() < deadline) { message }
   SystemClock.sleep(120)
  }
 }
 companion object {const val RESULT_OK=-1}
}
