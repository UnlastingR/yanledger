package io.github.unlastingr.yanledger

import java.math.BigDecimal
import java.math.BigInteger
import java.time.LocalDate
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

internal const val CASH_ID = "00000000-0000-4000-8000-000000000001"
internal const val BANK_ID = "00000000-0000-4000-8000-000000000002"
internal const val MAX_AMOUNT = 999_999_999_999_999L
internal val ledgerJson = Json
internal val idPattern = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
internal fun newId(): String = UUID.randomUUID().toString()

internal enum class Currency(val digits: Int, val label: String) {
    CNY(2, "人民币"), USD(2, "美元"), JPY(0, "日元"), KWD(3, "科威特第纳尔");

    fun parseMinor(input: String): Long? {
        val text = input.trim()
        if (text.length > 20 || !Regex("[0-9]+(?:\\.[0-9]{1,3})?").matches(text)) return null
        if ('.' in text && (digits == 0 || text.substringAfter('.').length > digits)) return null
        val minor = BigDecimal(text).movePointRight(digits)
        if (minor <= BigDecimal.ZERO || minor > BigDecimal.valueOf(MAX_AMOUNT)) return null
        return minor.longValueExact()
    }

    fun format(minor: BigInteger): String = BigDecimal(minor, digits).toPlainString()
    fun format(minor: Long): String = format(BigInteger.valueOf(minor))
}

internal enum class EntryType(val wire: String, val label: String) {
    EXPENSE("expense", "支出"), INCOME("income", "收入"), TRANSFER("transfer", "转账");

    val categories: List<Category>
        get() = when (this) {
            EXPENSE -> expenseCategories
            INCOME -> incomeCategories
            TRANSFER -> emptyList()
        }

    companion object {
        fun fromWire(wire: String): EntryType = entries.first { it.wire == wire }
    }
}

internal data class Category(val id: String, val label: String)
private val expenseCategories = listOf(
    Category("food", "餐饮"), Category("transport", "交通"), Category("shopping", "购物"),
    Category("housing", "居住"), Category("other_expense", "其他支出"),
)
private val incomeCategories = listOf(
    Category("salary", "工资"), Category("bonus", "奖金"), Category("other_income", "其他收入"),
)

@Serializable
internal data class Account(val name: String, val currency: String)

@Serializable
internal data class Entry(
    val type: String,
    val amountMinor: Long,
    val currency: String,
    val accountId: String,
    val toAccountId: String = "",
    val category: String = "",
    val date: String,
    val note: String = "",
) {
    fun validate(accounts: Map<String, Account>) {
        require(amountMinor in 1..MAX_AMOUNT) { "请输入有效的正金额" }
        val from = requireNotNull(accounts[accountId]) { "请选择账户" }
        require(currency == from.currency) { "账户币种已变化，请重新确认金额" }
        require(isLedgerDate(date)) { "请输入有效日期，格式为 YYYY-MM-DD" }
        require(note.codePointCount(0, note.length) <= 240 && '\u0000' !in note) { "备注最多 240 个字符" }

        val entryType = EntryType.fromWire(type)
        if (entryType == EntryType.TRANSFER) {
            val to = requireNotNull(accounts[toAccountId]) { "请选择转入账户" }
            require(toAccountId != accountId && from.currency == to.currency) { "请选择另一同币种账户" }
            require(category.isEmpty()) { "转账没有收支分类" }
        } else {
            require(toAccountId.isEmpty() && entryType.categories.any { it.id == category }) { "请选择分类" }
        }
    }

    fun accountImpact(id: String): Long = when {
        type == EntryType.TRANSFER.wire && toAccountId == id -> amountMinor
        accountId != id -> 0
        type == EntryType.INCOME.wire -> amountMinor
        else -> -amountMinor
    }
}

internal fun isLedgerDate(value: String): Boolean =
    value.length == 10 && value.take(4) != "0000" &&
        runCatching { LocalDate.parse(value).toString() == value }.getOrDefault(false)

@Serializable
internal data class Record(
    val id: String,
    val kind: String,
    val account: Account? = null,
    val entry: Entry? = null,
    val origin: String? = null,
    val createdAt: Long = 0,
    val deleted: Boolean = false,
)

internal val defaultAccounts = mapOf(CASH_ID to Account("现金", "CNY"), BANK_ID to Account("银行卡", "CNY"))
