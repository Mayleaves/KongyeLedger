package com.kongye.ledger

import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

internal data class ScreenPayment(val merchant: String, val cents: Long, val time: Long, val timeExplicit: Boolean = true, val kind: String = "checkout", val serial: String = "", val direction: String = "支出") {
    fun json(): JSONObject = JSONObject().put("merchant", merchant).put("cents", cents).put("time", time).put("timeExplicit", timeExplicit).put("kind",kind).put("serial",serial).put("direction",direction)
}

internal class ScreenCaptureKeys {
    private var foreground: String? = null
    private val untimed = mutableMapOf<Triple<String,String,Long>,String>()
    fun observePackage(packageName: String) {
        if(foreground!=packageName) { foreground=packageName;untimed.clear() }
    }
    fun forPayments(packageName: String,payments: List<ScreenPayment>): List<Pair<ScreenPayment,String>> {
        observePackage(packageName)
        if(payments.isEmpty())untimed.keys.removeAll { it.first!="alipay-redpacket" }
        return payments.map { payment ->
            val key=if(payment.serial.isNotBlank()) listOf(packageName,payment.kind,payment.serial,payment.cents).joinToString("|")
                else listOf(packageName,payment.kind,payment.merchant,payment.cents,if(payment.timeExplicit)payment.time else payment.time/60_000).joinToString("|")
            payment to if(payment.timeExplicit) key else untimed.getOrPut(Triple(payment.kind,payment.merchant,payment.cents)) { key }
        }
    }
}

internal object ScreenPaymentParser {
    private val amount = Regex("""[¥￥Y]\s*((?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\.[0-9]{2})(?!\d)""")
    private val cardAmount = Regex("""^(?:[¥￥Y]\s*)?((?:[0-9]{1,3}(?:,[0-9]{3})+|[0-9]+)\.[0-9]{2})$""")
    private val clock = Regex("""^(?:今天\s*)?([0-2]?\d):([0-5]\d)(?::([0-5]\d))?$""")
    private val completed = Regex("""^(?:支付成功|付款成功|交易成功|已支付|已付款)$""")
    private val walletPaid = Regex("""^(?:使用|便用)(?:零钱通?|雪钱通?|银行卡|信用卡|储蓄卡|余额|花呗)(?:支付|付款)$""")
    private val merchantField = Regex("""^(?:商户(?:名称)?|收款方|交易对方|商品|商家)[：:\s]*(.*)$""")

    private fun lines(packageName: String, text: String): List<String> {
        val lines = text.lines().map(String::trim).filter(String::isNotEmpty).map { line ->
            if (packageName != "com.tencent.mm") line
            else when {
                line == "微信友付" || line == "微信文付" -> "微信支付"
                line.startsWith('|') || line.startsWith('｜') || line.startsWith('丨') ->
                    line.trimStart('|','｜','丨',' ').takeIf { walletPaid.matches(it) } ?: line
                else -> line
            }
        }
        val header=lines.indexOf("微信支付")
        // Do not interpret the phone's status-bar clock as a payment's timestamp.
        return if(packageName=="com.tencent.mm" && header>=0 && lines.any { walletPaid.matches(it) }) lines.drop(header) else lines
    }

    // A visible WeChat page may contain several independent payment cards.
    // Only use a card's own timestamp; a partially visible card must not borrow the next card's time.
    fun parsePayments(packageName: String, text: String, now: Long): List<ScreenPayment> {
        val lines = lines(packageName,text)
        if (packageName != "com.tencent.mm" || lines.none { it == "微信支付" }) return listOfNotNull(parse(packageName, text, now))
        val anchors = lines.indices.filter { walletPaid.matches(lines[it]) }
        if (anchors.size <= 1) return listOfNotNull(parse(packageName, text, now))
        return anchors.mapIndexedNotNull { index, anchor ->
            val previous = anchors.getOrNull(index - 1) ?: -1
            val stampIndex = (previous + 1 until anchor).lastOrNull { clock.matches(lines[it]) }
                ?: return@mapIndexedNotNull null
            val date = lines.take(stampIndex).lastOrNull { cardDate.matches(it) }
            if (date != null && date != "今天") return@mapIndexedNotNull null
            val next = anchors.getOrNull(index + 1) ?: lines.size
            val nextStamp = (anchor + 1 until next).firstOrNull { clock.matches(lines[it]) } ?: lines.size
            val end = minOf(anchor + 4, nextStamp, next, lines.size)
            parse(packageName, (listOf("微信支付") + lines.subList(stampIndex, end)).joinToString("\n"), now)
        }.distinctBy { Triple(it.merchant, it.cents, it.time) }
    }

    private val cardDate = Regex("""^(?:今天|昨天|前天|(?:20\d{2}年)?\d{1,2}月\d{1,2}日|20\d{2}[-/.]\d{1,2}[-/.]\d{1,2})(?:\s+\d{1,2}:\d{2})?$""")

    fun parse(packageName: String, text: String, now: Long): ScreenPayment? {
        if (packageName !in paymentNotificationChannels.values) return null
        val lines = lines(packageName,text)
        if(packageName=="com.eg.android.AlipayGphone") {
            parseAlipayRedPacket(lines,now)?.let { return it }
        }
        if(packageName=="com.taobao.taobao") {
            parseTaobaoOrder(lines,now)?.let { return it }
        }
        if (packageName == "com.eg.android.AlipayGphone" || packageName in shoppingPaymentApps ||
            packageName == "com.tencent.mm" && lines.none { walletPaid.matches(it) }) {
            return parseCheckout(packageName, lines, now)
        }
        val anchors = lines.indices.filter { completed.matches(lines[it]) || walletPaid.matches(lines[it]) }
        if (anchors.size != 1) return null
        val anchor = anchors.single()
        val card = walletPaid.matches(lines[anchor])
        if (card && (packageName != "com.tencent.mm" || lines.none { it == "微信支付" })) return null
        val nearby = lines.subList((anchor - 6).coerceAtLeast(0), (anchor + 12).coerceAtMost(lines.size))
        if (nearby.any { it.contains("待付款") || it.contains("支付失败") || it.contains("退款成功") }) return null
        val values = if (card) {
            lines.drop(anchor + 1).take(3).mapNotNull { cardAmount.matchEntire(it)?.groupValues?.get(1) }
                .mapNotNull { runCatching { cents(it) }.getOrNull()?.takeIf { n -> n > 0 } }.distinct()
        } else amount.findAll(lines.drop(anchor + 1).take(8).joinToString("\n"))
            .mapNotNull { runCatching { cents(it.groupValues[1]) }.getOrNull()?.takeIf { n -> n > 0 } }.distinct().toList()
        if (values.size != 1) return null
        val zone = ZoneId.systemDefault()
        val today = Instant.ofEpochMilli(now).atZone(zone).toLocalDate()
        val stamp = if (card) {
            val preceding = lines.take(anchor)
            if (preceding.any { Regex("""^(?:昨天|前天)(?:\s+\d{1,2}:\d{2})?$""").matches(it) ||
                    Regex("""^20\d{2}[年/.-]\d{1,2}[月/.-]\d{1,2}日?(?:\s+\d{1,2}:\d{2})?$""").matches(it) }) return null
            val index = preceding.indexOfLast { clock.matches(it) }
            if (index < 0) return null
            val parts = clock.matchEntire(preceding[index])!!.groupValues
            val time = runCatching { LocalTime.of(parts[1].toInt(), parts[2].toInt(), parts[3].toIntOrNull() ?: 0) }.getOrNull() ?: return null
            today.atTime(time).atZone(zone).toInstant().toEpochMilli()
        } else now
        if (stamp > now + 60_000) return null
        val merchant = if (card) {
            lines.take(anchor).lastOrNull { line ->
                !clock.matches(line) && line != "微信支付" && line.length in 2..48 &&
                    !line.contains("详情") && !line.contains("通知") && !line.contains("优惠") &&
                    !line.contains("元") && !line.contains("备注") && !line.contains("有效期") &&
                    !line.contains("新消息") && !line.contains("兑换")
            }
        } else {
            nearby.indices.firstNotNullOfOrNull { index ->
                merchantField.matchEntire(nearby[index])?.let { match ->
                    match.groupValues[1].ifBlank { nearby.getOrNull(index + 1).orEmpty() }.takeIf { it.length in 2..48 }
                }
            }
        }
        if (merchant.isNullOrBlank()) return null
        // Small brand marks can be read together with the adjacent merchant label.
        val knownBrand = listOf("美团", "京东", "淘宝", "拼多多").firstOrNull {
            merchant.startsWith(it) && merchant.length <= it.length * 2 + 1
        }
        return ScreenPayment(knownBrand ?: merchant, values.single(), stamp, kind=if(card) "wechat-card" else "checkout")
    }

    // Qualifiers such as “极速” may have OCR errors; keep the completion phrase exact.
    private val checkoutComplete = Regex("""^[\p{IsHan}]{0,4}(?:支付|付款|交易|扣款)(?:成功|完成)$|^已(?:支付|付款)$""")
    private val checkoutIncomplete = Regex("""未|不|尚|无|请|待|非|后|若|如果|失败|取消|关闭|退款|收入|收款到账""")
    private val checkoutPrice = Regex("""^(?:实付(?:金额)?|支付金额|付款金额|订单实付)?[：:\s]*([-−]?)\s*[¥￥]?\s*((?:\d{1,3}(?:,\d{3})+|\d+)(?:\.\d{1,2})?)\s*(元)?$""")
    private val checkoutMerchant = Regex("""^(?:商户(?:名称|全称)?|收款(?:方|商家|商户)|交易对方|商家|商品说明)[：:\s]*(.*)$""")
    private val checkoutTime = Regex("""(?<!\d)(20\d{2})[-/.年](\d{1,2})[-/.月](\d{1,2})日?\s*(\d{1,2}):(\d{2})(?::(\d{2}))?""")
    private val otherPrice = Regex("""余额|优惠|原价|优惠券|立减|减免|运费|邮费|手续费|补贴""")

    private fun parseAlipayRedPacket(lines:List<String>,now:Long):ScreenPayment? {
        val received=lines.indices.filter { Regex("""^领取成功[，,、\s]*已存入余[额颜]\s*[>〉》]?\s*$""").matches(lines[it]) }
        if(received.size!=1)return null
        val end=received.single()
        val senderPattern=Regex("""^(.{1,48})发的红包\s*$""")
        val senders=(0 until end).filter { senderPattern.matches(lines[it]) }
        if(senders.size!=1)return null
        val start=senders.single()
        val amountPattern=Regex("""^[¥￥]?\s*((?:\d{1,3}(?:,\d{3})+|\d+)\.\d{1,2})\s*元?\s*$""")
        val values=lines.subList(start+1,end).mapNotNull {
            amountPattern.matchEntire(it)?.groupValues?.get(1)?.let { number -> runCatching { cents(number) }.getOrNull()?.takeIf { n -> n>0 } }
        }.distinct()
        if(values.size!=1)return null
        val sender=senderPattern.matchEntire(lines[start])!!.groupValues[1].trim()
        if(sender.isBlank())return null
        return ScreenPayment(sender,values.single(),now,timeExplicit=false,kind="alipay-redpacket",direction="收入")
    }

    private fun parseTaobaoOrder(lines: List<String>,now: Long): ScreenPayment? {
        if(lines.any { Regex("""^(?:待付款|等待买家付款|待支付|支付失败|付款失败|退款中|退款成功|已退款|交易关闭|订单已关闭)$""").matches(it) }) return null
        fun field(label:Regex):String? {
            val indices=lines.indices.filter { label.containsMatchIn(lines[it]) }
            if(indices.size!=1)return null
            val index=indices.single()
            val value=lines[index].replaceFirst(label,"").trim().removeSuffix("复制").trim()
            if(value.isNotBlank())return value
            return lines.getOrNull(index+1)?.takeUnless { it.contains("时间") || it.contains("交易号") || it.contains("订单号") }
                ?: lines.getOrNull(index-1)
        }
        val timeText=field(Regex("""^(?:付款时间|支付时间)[：:\s]*""")) ?: return null
        val parts=checkoutTime.matchEntire(timeText)?.groupValues ?: return null
        val stamp=runCatching {
            java.time.LocalDateTime.of(parts[1].toInt(),parts[2].toInt(),parts[3].toInt(),parts[4].toInt(),parts[5].toInt(),parts[6].toIntOrNull() ?: 0)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }.getOrNull() ?: return null
        if(stamp>now+60_000)return null
        val serial=sequenceOf("支付宝交易号","订单编号","订单号").mapNotNull {
            field(Regex("^$it[：:\\s]*"))?.replace(" ","")?.takeIf { value -> Regex("""\d{12,40}""").matches(value) }
        }.firstOrNull() ?: return null
        val priceLabels=lines.indices.filter { Regex("""^(?:实付款|实付金额)[：:\s]*""").containsMatchIn(lines[it]) }
        if(priceLabels.size!=1)return null
        val number="""(?:\d{1,3}(?:,\d{3})+|\d+)\.\d{1,2}"""
        val inline=Regex("""^(?:实付款|实付金额)[：:\s]*(?:共减\s*[¥￥]?\s*$number\s*)?(?:优惠解析\s*)?[¥￥]?\s*($number)\s*[>〉⌄∧]?\s*$""")
        val standalone=Regex("""^[¥￥]?\s*($number)\s*[>〉⌄∧^]?\s*$""")
        val at=priceLabels.single()
        val direct=inline.matchEntire(lines[at])?.groupValues?.get(1)
        val following=lines.drop(at+1).take(4).takeWhile { !it.contains("时间") && !it.contains("交易号") && !it.contains("订单号") }
            .mapNotNull { standalone.matchEntire(it)?.groupValues?.get(1) }
        // OCR may sort the value on the right just above the label on the left.
        // Never borrow a total/discount value from its preceding labelled row.
        val preceding=lines.getOrNull(at-1)?.takeIf {
            !Regex("""总价|合计|优惠|减免|运费|补贴""").containsMatchIn(lines.getOrNull(at-2).orEmpty())
        }?.let { standalone.matchEntire(it)?.groupValues?.get(1) }
        val amounts=if(direct!=null) listOf(direct) else following + listOfNotNull(preceding)
        val values=amounts.mapNotNull { runCatching { cents(it) }.getOrNull()?.takeIf { n -> n>0 } }.distinct()
        if(values.size!=1)return null
        val shops=lines.mapNotNull {
            Regex("""^(?:天猫|淘宝)?\s*([^¥￥\d]{2,64}(?:旗舰店|专营店|专卖店|店铺|店|商行))\s*[>〉》»]?$""").matchEntire(it)?.groupValues?.get(1)?.trim()
        }.distinct()
        return ScreenPayment(shops.singleOrNull() ?: "淘宝",values.single(),stamp,kind="taobao-order",serial=serial)
    }

    private fun parseCheckout(packageName: String, lines: List<String>, now: Long): ScreenPayment? {
        val anchors = lines.indices.filter { checkoutComplete.matches(lines[it]) && !checkoutIncomplete.containsMatchIn(lines[it]) }
        if (anchors.size != 1) return null
        val anchor = anchors.single()
        val nearby = lines.subList((anchor - 8).coerceAtLeast(0), (anchor + 14).coerceAtMost(lines.size))
        if (nearby.any { Regex("""待付款|待支付|未付款|支付失败|付款失败|交易关闭|退款成功|退款中|收入|收款到账""").containsMatchIn(it) }) return null
        val prices = nearby.indices.mapNotNull { index ->
            val line = nearby[index]
            if (otherPrice.containsMatchIn(line) || otherPrice.containsMatchIn(nearby.getOrNull(index - 1).orEmpty())) return@mapNotNull null
            val match = checkoutPrice.matchEntire(line) ?: return@mapNotNull null
            val hasUnit = line.contains('¥') || line.contains('￥') || line.endsWith('元') ||
                line.startsWith("实付") || line.startsWith("支付金额") || line.startsWith("付款金额") || line.startsWith("订单实付")
            if (!hasUnit && !match.groupValues[2].contains('.')) return@mapNotNull null
            runCatching { cents(match.groupValues[2]) }.getOrNull()?.takeIf { it > 0 }?.let { index to it }
        }
        if (prices.map { it.second }.distinct().size != 1) return null
        val amountIndex = prices.first().first
        val headingMerchant = nearby.take(amountIndex).lastOrNull {
            it.length in 2..64 && !checkoutComplete.matches(it) && !checkoutPrice.matches(it) &&
                !Regex("""^(?:实付(?:金额)?|支付金额|付款金额|交易金额|订单实付|人民币|商家|商户(?:名称|全称)?|收款方|交易对方|当前状态|支付状态)$""").matches(it) &&
                !otherPrice.containsMatchIn(it) && !Regex("""详情|账单|支付结果|收支明细|支付宝|美团支付|完成|时间|单号|付款方式|交易状态|VPN|主页|首页|留言|^\d[\d\s:./-]*$""").containsMatchIn(it)
        }
        val qrRecipient=if(packageName=="com.tencent.mm") lines.firstNotNullOfOrNull {
            Regex("""^(?:扫二维码|扫码)付款[-－—·：:\s]*给(.{1,48})$""").matchEntire(it)?.groupValues?.get(1)
        } else null
        val merchant = qrRecipient ?: headingMerchant ?: nearby.indices.firstNotNullOfOrNull { index ->
            checkoutMerchant.matchEntire(nearby[index])?.let { match ->
                val value = match.groupValues[1].ifBlank { nearby.getOrNull(index + 1).orEmpty() }
                value.takeIf { it.length in 2..64 && !checkoutPrice.matches(it) && !checkoutComplete.matches(it) &&
                    !checkoutMerchant.matches(it) && !it.contains("时间") && !it.contains("单号") }
            }
        } ?: shoppingPaymentApps[packageName] ?: return null
        val times = checkoutTime.findAll(lines.joinToString("\n")).map { it.groupValues }.toList()
        if (times.size > 1) return null
        val stamp = times.singleOrNull()?.let { parts ->
            runCatching {
                java.time.LocalDateTime.of(parts[1].toInt(), parts[2].toInt(), parts[3].toInt(),
                    parts[4].toInt(), parts[5].toInt(), parts[6].toIntOrNull() ?: 0)
                    .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
            }.getOrNull() ?: return null
        } ?: if (lines.any { it.contains("交易时间") || it.contains("付款时间") || it.contains("支付时间") || it.contains("下单时间") || it.contains("创建时间") || it.contains("转账时间") }) return null else now
        if (stamp > now + 60_000) return null
        return ScreenPayment(merchant, prices.first().second, stamp, times.isNotEmpty())
    }

    fun transaction(raw: JSONObject): ParseResult {
        val value = runCatching { JSONObject(raw.getString("body")) }.getOrNull()
            ?: return ParseResult(null, "无效的屏幕识别结果")
        val merchant = value.optString("merchant")
        val amount = value.optLong("cents")
        if (merchant.isBlank() || amount <= 0) return ParseResult(null, "缺少明确的商户或金额")
        val redPacket=value.optString("kind")=="alipay-redpacket"
        if(redPacket && (raw.optString("sender")!="com.eg.android.AlipayGphone" || value.optString("direction")!="收入"))
            return ParseResult(null,"红包来源或方向无效")
        return ParseResult(Txn(cents = amount, merchant = merchant, category = if(redPacket) "红包" else "其他", direction = if(redPacket) "收入" else "支出",
            time = value.getLong("time"), source = "自动", serial=value.optString("serial"), events = mutableListOf(raw.getString("id"))),
            "屏幕识别，请核对", 70)
    }
}
