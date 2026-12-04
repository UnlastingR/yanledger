package io.github.unlastingr.yanledger

import java.time.LocalDate
import java.time.LocalTime

private val senderPattern = Regex("^【([^】]{1,20})】")
private val cardTailPattern = Regex("""尾号\s*([0-9]{4})(?![0-9])""")
private val transactionPattern = Regex(
    """(消费|支出|扣款|入账|收入|存入)[ \t:]*(?:人民币|RMB|CNY|¥)[ \t]*([0-9]+(?:,[0-9]{3})*(?:\.[0-9]{1,2})?)\s*(?:元|(?=[,。;](?![0-9])|$))""",
)
private val datePattern = Regex("""(?<![0-9])([0-9]{4})[-/年]([0-9]{1,2})[-/月]([0-9]{1,2})日?\s+([0-9]{1,2}):([0-9]{2})(?::([0-9]{2}))?""")
private val balanceMarker = Regex("余额|可用额度|可用余额|剩余额度")
private val debitWords = setOf("消费", "支出", "扣款")

internal fun recognizeSms(text: String, pack: RulePack): Candidate? {
    if (text.length !in 1..2048 || '\u0000' in text) return null
    val normalized = normalizeText(text)
    if (spamWords.any { it in normalized } || listOf("优惠", "活动", "领取", "贷款", "退款", "失败").any { it in normalized }) return null
    val sender = senderPattern.find(normalized)?.groupValues?.get(1) ?: return null
    val bank = pack.banks.firstOrNull { sender in it.senders } ?: return null
    val transaction = balanceMarker.split(normalized, limit = 2).first()
    val tail = cardTailPattern.findAll(transaction).singleOrNull()?.groupValues?.get(1) ?: return null
    val match = transactionPattern.findAll(transaction).singleOrNull() ?: return null
    val direction = match.groupValues[1]
    val debit = direction in debitWords
    val date = datePattern.findAll(transaction).singleOrNull()?.groupValues?.let { parts ->
        runCatching {
            LocalDate.of(parts[1].toInt(), parts[2].toInt(), parts[3].toInt()).atTime(
                LocalTime.of(parts[4].toInt(), parts[5].toInt(), parts[6].toIntOrNull() ?: 0),
            ).toString().replace('T', ' ')
        }.getOrNull()
    }
    val page = buildString {
        appendLine(if (debit) "银行卡支出" else "银行卡入账")
        appendLine("交易状态:交易成功")
        appendLine("交易金额:¥${match.groupValues[2]}")
        appendLine("交易方向:$direction")
        if (date != null) appendLine("交易时间:$date")
        appendLine("商户:${bank.name}")
    }
    return DeclarativeAdapter(Source.BANK_SMS)
        .recognize(page.lineSequence().filter(String::isNotBlank).toList(), Channel.SMS, pack)
        ?.copy(cardTail = tail)
}
