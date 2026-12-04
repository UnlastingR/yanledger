package io.github.unlastingr.yanledger

import java.io.InputStream
import java.text.Normalizer
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

internal const val MAX_RULE_BYTES = 24_576
internal const val MAX_TEXT_CHARS = 8192

internal enum class Source(val key: String, val title: String, val packageName: String?) {
    WECHAT("wechat", "微信支付", "com.tencent.mm"),
    ALIPAY("alipay", "支付宝", "com.eg.android.AlipayGphone"),
    PINDUODUO("pinduoduo", "拼多多", "com.xunmeng.pinduoduo"),
    TAOBAO("taobao", "淘宝", "com.taobao.taobao"),
    JD("jd", "京东", "com.jingdong.app.mall"),
    MEITUAN("meituan", "美团", "com.sankuai.meituan"),
    WAIMAI("waimai", "美团外卖", "com.sankuai.meituan.takeoutnew"),
    DOUYIN("douyin", "抖音", "com.ss.android.ugc.aweme"),
    UNIONPAY("unionpay", "云闪付", "com.unionpay"),
    BANK_SMS("bank_sms", "银行交易短信", null);

    companion object {
        fun fromKey(key: String): Source? = entries.firstOrNull { it.key == key }
        fun fromPackage(name: String): Source? = entries.firstOrNull { it.packageName == name }
    }
}

internal enum class Channel(val key: String, val title: String) {
    PAGE("page", "页面"), TEXT("text", "分享 / 粘贴"), NOTIFICATION("notification", "通知"),
    SMS("sms", "短信分享"), SMS_AUTO("sms_auto", "短信自动"),
}

internal enum class Scenario(val type: EntryType, val title: String, val directions: Set<String>) {
    PAYMENT(EntryType.EXPENSE, "付款", setOf("支出", "付款", "消费", "扣款")),
    RECEIPT(EntryType.INCOME, "收款", setOf("收入", "收款", "入账", "存入")),
    REFUND(EntryType.INCOME, "退款", setOf("收入", "退款入账", "入账")),
    TRANSFER_OUT(EntryType.EXPENSE, "转出", setOf("转出", "支出")),
    TRANSFER_IN(EntryType.INCOME, "转入", setOf("转入", "收入")),
    RED_PACKET_OUT(EntryType.EXPENSE, "发红包", setOf("支出", "发出")),
    RED_PACKET_IN(EntryType.INCOME, "收红包", setOf("收入", "收到")),
    WITHDRAWAL(EntryType.TRANSFER, "提现", setOf("转账", "提现")),
    TOP_UP(EntryType.TRANSFER, "充值", setOf("转账", "充值")),
}

@Serializable
internal data class LayoutRule(
    val id: String,
    val scenario: String,
    val channels: List<String> = listOf("page", "text"),
    val titles: List<String>,
    val success: List<String>,
    val statusLabels: List<String>,
    val amountLabels: List<String>,
    val directionLabels: List<String>,
    val timeLabels: List<String>,
    val referenceLabels: List<String>,
    val merchantLabels: List<String>,
    val requiresTime: Boolean = false,
)

@Serializable
internal data class BankHint(val name: String, val senders: List<String>)

@Serializable
internal data class RulePack(
    val schemaVersion: Int,
    val source: String,
    val version: Int,
    val layouts: List<LayoutRule>,
    val banks: List<BankHint> = emptyList(),
)

@Serializable
internal data class RuleHistory(
    val current: RulePack,
    val previous: RulePack? = null,
    val highestVersion: Int = maxOf(current.version, previous?.version ?: 0),
)

internal fun normalizeText(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC).trim()

internal fun parseRule(text: String): RulePack {
    require(text.toByteArray(Charsets.UTF_8).size <= MAX_RULE_BYTES) { "规则文件超过 24 KiB" }
    val pack = try {
        ledgerJson.decodeFromString<RulePack>(text)
    } catch (_: SerializationException) {
        throw IllegalArgumentException("规则 JSON 或字段格式无效")
    }
    return validatePack(pack)
}

internal fun validatePack(pack: RulePack): RulePack {
    require(pack.schemaVersion == 1) { "此 APK 不支持该规则格式版本" }
    val source = requireNotNull(Source.fromKey(pack.source)) { "规则指定了未知来源" }
    require(pack.version in 1..1_000_000) { "规则版本号无效" }
    require(pack.layouts.size in 1..10 && pack.layouts.map { it.id }.distinct().size == pack.layouts.size) {
        "规则必须包含 1 至 10 个不同编号的样式"
    }
    require(if (source == Source.BANK_SMS) pack.banks.size in 1..20 else pack.banks.isEmpty()) {
        "仅短信规则可定义银行发送方提示"
    }
    val banks = pack.banks.map { bank ->
        BankHint(checkedTerms(listOf(bank.name)).single(), checkedTerms(bank.senders))
    }
    val senders = banks.flatMap { it.senders }
    require(senders.distinct().size == senders.size) { "银行发送方提示不能重复" }
    return pack.copy(banks = banks, layouts = pack.layouts.map { rule ->
        require(Regex("[a-z0-9_]{1,32}").matches(rule.id)) { "样式编号格式无效" }
        require(Scenario.entries.any { it.name.lowercase() == rule.scenario }) { "未知交易场景" }
        require(rule.channels.isNotEmpty() && rule.channels.distinct().size == rule.channels.size &&
            rule.channels.all { channel ->
                if (source == Source.BANK_SMS) channel == Channel.SMS.key
                else channel in setOf(Channel.PAGE.key, Channel.TEXT.key, Channel.NOTIFICATION.key)
            } && (Channel.NOTIFICATION.key !in rule.channels || source in setOf(Source.WECHAT, Source.ALIPAY))) {
            "来源与入口组合不受支持"
        }
        val normalized = rule.copy(
            titles = checkedTerms(rule.titles), success = checkedTerms(rule.success),
            statusLabels = checkedTerms(rule.statusLabels), amountLabels = checkedTerms(rule.amountLabels),
            directionLabels = checkedTerms(rule.directionLabels), timeLabels = checkedTerms(rule.timeLabels),
            referenceLabels = checkedTerms(rule.referenceLabels, required = false),
            merchantLabels = checkedTerms(rule.merchantLabels, required = false),
        )
        val labels = with(normalized) {
            statusLabels + amountLabels + directionLabels + timeLabels + referenceLabels + merchantLabels
        }
        require(labels.distinct().size == labels.size) { "同一样式内的字段标签不能重复" }
        normalized
    })
}

private fun checkedTerms(terms: List<String>, required: Boolean = true): List<String> {
    val normalized = terms.map(::normalizeText)
    require(normalized.size in (if (required) 1 else 0)..8 &&
        normalized.distinct().size == normalized.size &&
        normalized.all { it.length in 1..36 && ':' !in it && it.none(Char::isISOControl) }) {
        "匹配词必须是 1 至 36 字符的单行文字，每组最多 8 个"
    }
    return normalized
}

internal fun readRule(input: InputStream): String =
    strictUtf8(readBounded(input, MAX_RULE_BYTES, "规则文件超过 24 KiB"))

internal fun readBounded(input: InputStream, limit: Int, error: String): ByteArray {
    val output = java.io.ByteArrayOutputStream(minOf(8192, limit))
    val buffer = ByteArray(minOf(8192, limit + 1))
    while (output.size() <= limit) {
        val read = input.read(buffer, 0, minOf(buffer.size, limit + 1 - output.size()))
        if (read == -1) return output.toByteArray()
        output.write(buffer, 0, read)
    }
    throw IllegalArgumentException(error)
}

internal fun strictUtf8(bytes: ByteArray): String = try {
    bytes.decodeToString(throwOnInvalidSequence = true)
} catch (_: java.nio.charset.CharacterCodingException) {
    throw IllegalArgumentException("文件需要使用 UTF-8")
}

internal interface RuleStorage {
    fun read(source: Source): String?
    fun write(source: Source, value: String): Boolean
}

internal class Rules(private val bundled: Map<Source, RulePack>, private val storage: RuleStorage) {
    private val state = MutableStateFlow(bundled.mapValues { (source, defaults) ->
        restore(source) ?: RuleHistory(defaults)
    })
    val versions: StateFlow<Map<Source, RuleHistory>> = state

    fun active(source: Source): RulePack = state.value.getValue(source).current

    fun builtIn(source: Source): RulePack = bundled.getValue(source)

    @Synchronized
    fun install(text: String): RulePack {
        val pack = parseRule(text)
        val source = requireNotNull(Source.fromKey(pack.source))
        val history = state.value.getValue(source)
        require(pack.version > history.current.version) { "导入版本必须高于当前版本，可使用回退切换旧版" }
        install(source, pack, history)
        return pack
    }

    @Synchronized
    fun installRemote(source: Source, text: String): RuleUpdateResult {
        val pack = parseRule(text)
        require(pack.source == source.key) { "签名包的来源与所选来源不符" }
        val history = state.value.getValue(source)
        if (pack == history.current) return RuleUpdateResult(pack.version, changed = false)
        require(pack.version > history.highestVersion) { "远端版本未超过已接受的最高版本，仍使用原规则" }
        install(source, pack, history)
        return RuleUpdateResult(pack.version, changed = true)
    }

    private fun install(source: Source, pack: RulePack, history: RuleHistory) {
        replace(source, RuleHistory(pack, history.current, maxOf(pack.version, history.highestVersion)))
    }

    @Synchronized
    fun rollback(source: Source) {
        val history = state.value.getValue(source)
        val previous = requireNotNull(history.previous) { "没有可回退的版本" }
        replace(source, history.copy(current = previous, previous = history.current))
    }

    @Synchronized
    fun reset(source: Source) {
        val history = state.value.getValue(source)
        val defaults = bundled.getValue(source)
        if (history.current != defaults) replace(source, history.copy(current = defaults, previous = history.current))
    }

    private fun restore(source: Source): RuleHistory? {
        val saved = storage.read(source) ?: return null
        if (saved.toByteArray().size > MAX_RULE_BYTES * 2 + 256) return null
        return runCatching {
            val history = ledgerJson.decodeFromString<RuleHistory>(saved)
            val current = validatePack(history.current)
            val previous = history.previous?.let(::validatePack)
            require(current.source == source.key && (previous == null || previous.source == source.key))
            require(history.highestVersion in maxOf(current.version, previous?.version ?: 0)..1_000_000)
            RuleHistory(current, previous, maxOf(history.highestVersion, bundled.getValue(source).version))
        }.getOrNull()
    }

    private fun replace(source: Source, history: RuleHistory) {
        require(storage.write(source, ledgerJson.encodeToString(history))) { "保存规则失败，仍使用原版本" }
        state.value = state.value + (source to history)
    }
}
