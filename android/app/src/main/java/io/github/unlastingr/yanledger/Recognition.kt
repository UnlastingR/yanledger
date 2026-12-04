package io.github.unlastingr.yanledger

import java.security.MessageDigest
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.ResolverStyle
import kotlinx.serialization.Serializable

@Serializable
internal data class Candidate(
    val source: String,
    val channel: String,
    val scenario: String,
    val ruleVersion: Int,
    val amountMinor: Long?,
    val direction: String?,
    val occurredAt: String?,
    val merchant: String?,
    val stableKey: String?,
    val cardTail: String? = null,
) {
    val incomplete: Boolean get() = amountMinor == null || direction == null || occurredAt == null

    fun occurrenceKey(): String? {
        if (amountMinor == null || occurredAt == null || direction == null) return null
        return digest("$amountMinor|$direction|$occurredAt")
    }

    fun weakKey(): String? {
        if (amountMinor == null || occurredAt == null || direction == null || merchant == null) return null
        return digest("$amountMinor|$direction|$occurredAt|$merchant")
    }

    fun suggestedCategory(): Category? {
        val text = merchant ?: return null
        if (direction != "expense") return null
        val id = when {
            listOf("餐", "茶", "咖啡").any(text::contains) -> "food"
            listOf("地铁", "公交").any(text::contains) -> "transport"
            else -> return null
        }
        return EntryType.EXPENSE.categories.firstOrNull { it.id == id }
    }
}

internal interface SourceAdapter {
    fun recognize(lines: List<String>, channel: Channel, rules: RulePack): Candidate?
}

internal class Recognition(private val activeRules: (Source) -> RulePack) {
    private val adapters = Source.entries.associateWith(::DeclarativeAdapter)

    fun sharedText(raw: String): Candidate? =
        if (raw.trimStart().startsWith("【")) recognize(raw, Channel.SMS)
        else recognize(raw, Channel.TEXT)

    fun recognize(raw: String, channel: Channel, knownSource: Source? = null): Candidate? {
        if (channel == Channel.SMS) return recognizeSms(raw, activeRules(Source.BANK_SMS))
        if (channel == Channel.SMS_AUTO) return null
        if (raw.length !in 1..MAX_TEXT_CHARS || '\u0000' in raw) return null
        val lines = raw.lineSequence().map(::normalizeText).filter(String::isNotEmpty).take(151).toList()
        if (lines.size !in 2..150 || lines.any { it.length > 240 }) return null
        val indicated = Source.entries.filter { it.title in lines }
        val source = knownSource ?: indicated.singleOrNull() ?: return null
        if (indicated.any { it != source }) return null
        if (channel == Channel.NOTIFICATION && lines.any { line -> spamWords.any { it in line } }) return null
        return adapters.getValue(source).recognize(lines, channel, activeRules(source))
    }

    fun receivedSms(raw: String, bank: BankHint): Candidate? =
        recognizeSms(raw, activeRules(Source.BANK_SMS), bank)
}

internal val spamWords = listOf("验证码", "动态码", "校验码", "登录提醒", "优惠券", "营销", "退订")
private val failureValues = setOf("待付款", "未支付", "支付失败", "交易关闭", "处理中", "已撤销", "失败", "待确认")
private val moneyPattern = Regex("""[0-9]+(?:\.[0-9]{1,2})?|[0-9]{1,3}(?:,[0-9]{3})+(?:\.[0-9]{1,2})?""")
private val referencePattern = Regex("[A-Za-z0-9_-]{8,64}")
private val timeFormats = listOf("uuuu-MM-dd HH:mm:ss", "uuuu-MM-dd HH:mm", "uuuu/MM/dd HH:mm:ss", "uuuu/MM/dd HH:mm")
    .map { DateTimeFormatter.ofPattern(it).withResolverStyle(ResolverStyle.STRICT) }

internal class DeclarativeAdapter(private val source: Source) : SourceAdapter {
    override fun recognize(lines: List<String>, channel: Channel, rules: RulePack): Candidate? =
        rules.layouts.mapNotNull { layout -> match(lines, channel, rules.version, layout) }.singleOrNull()

    private fun match(lines: List<String>, channel: Channel, version: Int, layout: LayoutRule): Candidate? {
        if (channel.key !in layout.channels || layout.titles.none { it in lines }) return null
        val scenario = Scenario.entries.first { it.name.lowercase() == layout.scenario }
        val labels = with(layout) {
            statusLabels + amountLabels + directionLabels + timeLabels + referenceLabels + merchantLabels
        }
        val fields = extractFields(lines, labels, layout.titles + layout.success)
        val statuses = fields.valuesFor(layout.statusLabels)
        if (lines.any { it in failureValues } || statuses.any { it !in layout.success } ||
            layout.success.none { it in lines || it in statuses }) return null
        if (scenario == Scenario.PAYMENT && (lines.any { it in otherTransactions } ||
                lines.any { line -> line.substringBefore(':').trim() in otherAmountLabels })) return null

        val amounts = fields.valuesFor(layout.amountLabels)
        val directions = fields.valuesFor(layout.directionLabels)
        val times = fields.valuesFor(layout.timeLabels)
        val references = fields.valuesFor(layout.referenceLabels)
        if (listOf(amounts, directions, times, references).any { it.size > 1 }) return null
        if (directions.any { it !in scenario.directions }) return null
        val amount = amounts.singleOrNull()?.let(::parseMoney)
        val time = times.singleOrNull()?.let(::parseTime)
        if (time == null && (layout.requiresTime || amount == null)) return null
        val merchant = fields.valuesFor(layout.merchantLabels).singleOrNull()?.takeIf { it.length in 1..48 }
        val reference = references.singleOrNull()?.takeIf(referencePattern::matches)
        return Candidate(
            source.key, channel.key, layout.scenario, version, amount,
            scenario.type.wire.takeIf { directions.isNotEmpty() }, time, merchant,
            reference?.let { source.key + ":" + digest("${source.key}|${layout.scenario}|$it") },
        )
    }

    private companion object {
        val otherTransactions = setOf("退款成功", "退款详情", "已退款", "转账成功", "转账详情", "收款成功", "红包详情")
        val otherAmountLabels = setOf("退款金额", "转账金额", "收款金额", "充值金额", "提现金额")
    }
}

private fun extractFields(lines: List<String>, labels: List<String>, headings: List<String>): Map<String, Set<String>> {
    val fields = mutableMapOf<String, MutableSet<String>>()
    lines.forEachIndexed { index, line ->
        val label = line.substringBefore(':').trim()
        if (label in labels) {
            val next = lines.getOrNull(index + 1)
            val value = if (':' in line) line.substringAfter(':').trim()
            else next?.takeUnless { it in headings || it.substringBefore(':').trim() in labels }.orEmpty()
            if (value.isNotEmpty()) fields.getOrPut(label, ::mutableSetOf).add(value)
        }
    }
    return fields
}

private fun Map<String, Set<String>>.valuesFor(labels: List<String>): Set<String> =
    labels.flatMap { this[it].orEmpty() }.toSet()

private fun parseMoney(text: String): Long? {
    if (!text.startsWith("¥") && !text.endsWith("元") && !text.startsWith("CNY ")) return null
    val number = text.removePrefix("¥").removePrefix("CNY ").removeSuffix("元").trim()
    if (!moneyPattern.matches(number)) return null
    return Currency.CNY.parseMinor(number.replace(",", ""))
}

private fun parseTime(text: String): String? = timeFormats.firstNotNullOfOrNull { format ->
    runCatching { LocalDateTime.parse(text, format) }.getOrNull()?.takeIf { it.year in 1..9999 }?.toString()
}

internal fun digest(text: String): String = MessageDigest.getInstance("SHA-256").digest(text.toByteArray())
    .joinToString("") { "%02x".format(it) }

internal class EventDebouncer(private val intervalMillis: Long = 2_000) {
    private val seen = LinkedHashMap<String, Long>()

    fun accept(windowKey: String, fingerprint: String, now: Long): Boolean {
        seen.entries.removeAll { now - it.value >= intervalMillis }
        val key = "$windowKey:$fingerprint"
        if (key in seen) return false
        if (seen.size >= 24) seen.remove(seen.keys.first())
        seen[key] = now
        return true
    }
}
