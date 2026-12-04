package io.github.unlastingr.yanledger

import java.io.File
import kotlin.system.measureNanoTime
import kotlinx.serialization.Serializable
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

@Serializable
private data class Sample(
    val name: String,
    val channel: String,
    val lines: List<String>,
    val source: String? = null,
    val expectedAmount: Long? = null,
    val expectedDirection: String? = null,
    val expectedScenario: String? = null,
    val partial: Boolean = false,
    val expectedTail: String? = null,
)

class RecognitionTest {
    private val bundled = Source.entries.associateWith { source ->
        parseRule(File("src/main/assets/recognition/${source.key}.json").readText())
    }
    private val samples = javaClass.getResourceAsStream("/recognition/cases.json")!!.reader().use {
        ledgerJson.decodeFromString<List<Sample>>(it.readText())
    }
    private val engine = Recognition(bundled::getValue)

    @Test fun fixtureCoverageAndTiming() {
        samples.forEach(::evaluate)
        var falseTriggers = 0
        var missed = 0
        var correctAmount = 0
        var correctDirection = 0
        val timings = samples.associateWith { sample ->
            val candidate = recognize(sample)
            if (sample.expectedScenario == null && candidate != null) falseTriggers++
            if (sample.expectedScenario != null && candidate == null) missed++
            if (sample.expectedAmount != null && candidate?.amountMinor == sample.expectedAmount) correctAmount++
            if (sample.expectedDirection != null && candidate?.direction == sample.expectedDirection) correctDirection++
            List(20) { measureNanoTime { recognize(sample) } }
        }
        println("样本 ${samples.size}，误触发 $falseTriggers，漏识别 $missed，金额 $correctAmount/${samples.count { it.expectedAmount != null }}，方向 $correctDirection/${samples.count { it.expectedDirection != null }}")
        timings.keys.groupBy { it.source ?: it.lines.first() }.forEach { (source, cases) ->
            val ordered = cases.flatMap { timings.getValue(it) }.sorted()
            println("$source · ${cases.size} 夹具 · p50 ${ordered[ordered.size / 2] / 1000} µs · p95 ${ordered[(ordered.size * 95 / 100).coerceAtMost(ordered.lastIndex)] / 1000} µs")
        }
    }

    @Test fun ruleUpdateChangesRecognitionAndRollsBack() {
        val storage = MemoryRuleStorage()
        val rules = Rules(bundled, storage)
        val engine = Recognition(rules::active)
        val old = samples.first { it.name == "wechat_payment" }.lines.joinToString("\n")
        val changed = old.replace("\n支付成功\n", "\n新版付款凭证\n")
        val v1 = bundled.getValue(Source.WECHAT)
        val v2 = v1.copy(version = 2, layouts = v1.layouts.map {
            if (it.id == "payment") it.copy(titles = listOf("新版付款凭证")) else it
        })
        assertNull(engine.sharedText(changed))
        rules.install(ledgerJson.encodeToString(v2))
        assertEquals(2, engine.sharedText(changed)?.ruleVersion)
        assertNull(engine.sharedText(old))
        assertEquals(2, Rules(bundled, storage).active(Source.WECHAT).version)
        assertThrows(IllegalArgumentException::class.java) { rules.install("""{"script":"anything"}""") }
        assertThrows(IllegalArgumentException::class.java) {
            rules.install(ledgerJson.encodeToString(v2.copy(schemaVersion = 2, version = 3)))
        }
        storage.writesAllowed = false
        assertThrows(IllegalArgumentException::class.java) { rules.reset(Source.WECHAT) }
        assertEquals(2, engine.sharedText(changed)?.ruleVersion)
        storage.writesAllowed = true
        rules.rollback(Source.WECHAT)
        assertEquals(1, engine.sharedText(old)?.ruleVersion)
        assertNull(engine.sharedText(changed))
    }

    @Test fun receivedSmsSeparatesTrustedEntryFromTheShareAndRejectsSecrets() {
        val sample = samples.first { it.channel == Channel.SMS.key && it.expectedAmount != null }
        val raw = sample.lines.joinToString("\n")
        val bank = bundled.getValue(Source.BANK_SMS).banks.first { hint ->
            hint.senders.any { raw.startsWith("【$it】") }
        }
        val allowed = engine.receivedSms(raw, bank)
        assertEquals(Channel.SMS_AUTO.key, allowed?.channel)
        assertEquals(sample.expectedAmount, allowed?.amountMinor)
        assertEquals(sample.expectedDirection, allowed?.direction)
        assertEquals(Channel.SMS.key, engine.sharedText(raw)?.channel)
        val another = bundled.getValue(Source.BANK_SMS).banks.first { it.name != bank.name }
        assertNull(engine.receivedSms(raw, another))
        assertNull(engine.recognize(raw, Channel.SMS_AUTO))
        assertNull(engine.receivedSms("$raw 一次性密码 000000", bank))
        assertNull(engine.receivedSms("$raw 交易登录验证 000000", bank))
        assertNull(engine.receivedSms(raw.replace(Regex("[0-9]{4}[-/年][0-9]{1,2}[-/月][0-9]{1,2}日? [0-9]{2}:[0-9]{2}"), "日期缺失"), bank))
    }

    @Test fun referencesAndEventDebouncePreserveSamePriceTransactions() {
        val pay = samples.first { it.name == "wechat_payment" }
        val original = recognize(pay)!!
        val repeated = recognize(pay)!!
        val newRef = pay.lines.map { it.replace("FIXwechatpayment0001", "FIXwechatpayment0002") }
        val other = recognize(pay.copy(lines = newRef))!!
        assertNotNull(original.stableKey)
        assertEquals(original.stableKey, repeated.stableKey)
        assertTrue(original.stableKey != other.stableKey)
        assertEquals(original.amountMinor, other.amountMinor)
        val events = EventDebouncer()
        assertTrue(events.accept("wechat:1", digest(pay.lines.toString()), 1))
        assertFalse(events.accept("wechat:1", digest(pay.lines.toString()), 2))
        assertTrue(events.accept("wechat:1", digest(newRef.toString()), 3))
        assertTrue(events.accept("wechat:1", digest(pay.lines.toString()), 2001))
    }

    @Test fun amountKeypadRespectsCurrencyAndSupportsCorrections() {
        fun type(keys: String, currency: Currency): String =
            keys.fold("") { value, key -> updateAmount(value, key.toString(), currency) }

        assertEquals("12.50", type("012.502", Currency.CNY))
        assertEquals("0.105", type(".1056", Currency.KWD))
        assertEquals("18", type("1.8", Currency.JPY))
        assertEquals("12.", updateAmount("12.5", "backspace", Currency.CNY))
        assertEquals("", updateAmount("12.5", "clear", Currency.CNY))
        assertEquals(MAX_AMOUNT, Currency.CNY.parseMinor(type("99999999999999.99", Currency.CNY)))
        assertEquals("12.3", type("12..3", Currency.CNY))
    }

    @Test fun moneyMinorUnitsAndTransferImpact() {
        assertEquals(123L, Currency.CNY.parseMinor("1.23"))
        assertEquals(201L, Currency.JPY.parseMinor("201"))
        assertNull(Currency.JPY.parseMinor("1.01"))
        assertEquals(1011L, Currency.KWD.parseMinor("1.011"))
        assertNull(Currency.CNY.parseMinor("9.999"))
        assertNull(Currency.CNY.parseMinor("0.00"))
        assertNull(Currency.CNY.parseMinor("-1"))
        val transfer = Entry("transfer", 123, "CNY", CASH_ID, BANK_ID, date = "2026-12-04")
        transfer.validate(defaultAccounts)
        assertEquals(-123L, transfer.accountImpact(CASH_ID))
        assertEquals(123L, transfer.accountImpact(BANK_ID))
        assertThrows(IllegalArgumentException::class.java) {
            transfer.validate(defaultAccounts + (BANK_ID to Account("日元", "JPY")))
        }
    }

    private fun recognize(sample: Sample): Candidate? {
        val channel = Channel.entries.first { it.key == sample.channel }
        return engine.recognize(sample.lines.joinToString("\n"), channel, sample.source?.let(Source::fromKey))
    }

    private fun evaluate(sample: Sample) {
        val candidate = recognize(sample)
        if (sample.expectedScenario == null) {
            assertNull(sample.name, candidate)
        } else {
            requireNotNull(candidate) { "漏识别 ${sample.name}" }
            assertEquals(sample.name, sample.expectedScenario, candidate.scenario)
            assertEquals(sample.name, sample.expectedAmount, candidate.amountMinor)
            assertEquals(sample.name, sample.expectedDirection, candidate.direction)
            assertEquals(sample.name, sample.partial, candidate.incomplete)
            assertEquals(sample.name, sample.expectedTail, candidate.cardTail)
        }
    }
}

private class MemoryRuleStorage : RuleStorage {
    private val values = mutableMapOf<Source, String>()
    var writesAllowed = true
    override fun read(source: Source): String? = values[source]
    override fun write(source: Source, value: String): Boolean {
        if (!writesAllowed) return false
        values[source] = value
        return true
    }
}
