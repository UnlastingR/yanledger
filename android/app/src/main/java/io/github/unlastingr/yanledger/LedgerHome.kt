package io.github.unlastingr.yanledger

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.math.BigInteger
import java.time.LocalDate
import java.time.YearMonth

private val jadeLight = Color(0xFFD0EEE3)
private val jadeHighlight = Color(0xFFFFF0C6)

@Composable
internal fun LedgerHome(snapshot: LedgerSnapshot, modifier: Modifier, state: LazyListState, edit: (LedgerRow) -> Unit) {
    val month = YearMonth.now()
    val monthly = remember(snapshot.entries, month) {
        snapshot.entries.map { it.second }.filter { it.date.startsWith(month.toString()) }.groupBy { it.currency }
    }
    val byDay = remember(snapshot.entries) { snapshot.entries.groupBy { it.second.date } }
    LazyColumn(
        modifier.background(ledgerPaper).testTag("ledger_list"), state = state,
        contentPadding = PaddingValues(bottom = 88.dp),
    ) {
        item(key = "month") { MonthHeader(month, monthly) }
        if (byDay.isEmpty()) {
            item {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 26.dp)) {
                    Text("还没有账单", style = MaterialTheme.typography.titleMedium, color = ledgerInk)
                    Text("点右下角的 ＋ 记一笔", Modifier.padding(top = 5.dp),
                        color = ledgerMuted, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        byDay.forEach { (date, entries) ->
            item(key = date) { DaySummary(LocalDate.parse(date), entries.map { it.second }, month.year) }
            items(entries, key = { it.first.id }) { (row, entry) ->
                Surface(onClick = { edit(row) }, color = ledgerPaper, modifier = Modifier.fillMaxWidth()) {
                    LedgerLine(snapshot.accounts, row, entry)
                }
                HorizontalDivider(Modifier.padding(start = 60.dp, end = 14.dp), color = ledgerRule, thickness = .5.dp)
            }
        }
    }
}

@Composable
private fun MonthHeader(month: YearMonth, byCurrency: Map<String, List<Entry>>) {
    val currencies = (listOf(Currency.CNY.name) + byCurrency.keys).distinct()
    Box(
        Modifier.fillMaxWidth().clipToBounds().background(
            Brush.horizontalGradient(listOf(ledgerNight, Color(0xFF286C5D))),
        ).testTag("month_header"),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val w = size.width
            val h = size.height
            repeat(6) { i ->
                val rise = i * h * .076f
                val contour = Path().apply {
                    moveTo(w * .20f, h + rise)
                    cubicTo(w * .57f, h * .70f + rise, w * .50f, h * .12f + rise, w * 1.05f, -h * .13f + rise)
                }
                drawPath(contour, Color(0xFFA2D3BC).copy(alpha = .22f), style = Stroke(1.dp.toPx()))
            }
        }
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 18.dp).padding(top = 8.dp, bottom = 17.dp),
            verticalArrangement = Arrangement.spacedBy(13.dp),
        ) {
            Row(
                Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("砚账", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold,
                    letterSpacing = 2.sp, color = ledgerPaper)
                Text(
                    "${month.year} 年 ${month.monthValue} 月",
                    Modifier.border(1.dp, jadeLight.copy(alpha = .42f), RoundedCornerShape(18.dp))
                        .padding(horizontal = 11.dp, vertical = 5.dp),
                    color = ledgerPaper, style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Medium,
                )
            }
            for (code in currencies) {
                val amount = Currency.valueOf(code)
                val records = byCurrency[code].orEmpty()
                val income = sum(records, EntryType.INCOME)
                val expense = sum(records, EntryType.EXPENSE)
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(if (code == "CNY") "本月收支" else code,
                        style = MaterialTheme.typography.labelMedium, color = jadeLight)
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MonthValue("结余", amount.format(income - expense), jadeHighlight, Modifier.weight(1.25f))
                        MonthValue("收入", amount.format(income), ledgerPaper, Modifier.weight(1f))
                        MonthValue("支出", amount.format(expense), ledgerPaper, Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun MonthValue(label: String, value: String, color: Color, modifier: Modifier) {
    Column(modifier) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = jadeLight)
        Text(value, Modifier.horizontalScroll(rememberScrollState()), color = color,
            fontWeight = FontWeight.SemiBold, maxLines = 1,
            fontSize = if (value.length < 9) 24.sp else 18.sp,
            style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"))
    }
}

@Composable
private fun DaySummary(day: LocalDate, entries: List<Entry>, currentYear: Int) {
    val dayName = listOf("一", "二", "三", "四", "五", "六", "日")[day.dayOfWeek.value - 1]
    val label = if (day.year == currentYear) "${day.monthValue}月${day.dayOfMonth}日 周$dayName"
        else "${day.year}年${day.monthValue}月${day.dayOfMonth}日"
    Row(
        Modifier.fillMaxWidth().background(ledgerIvory).padding(horizontal = 14.dp, vertical = 7.dp).testTag("ledger_day"),
        horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(label, Modifier.semantics { heading() }, fontWeight = FontWeight.SemiBold,
            style = MaterialTheme.typography.labelLarge, color = ledgerInk)
        Spacer(Modifier.weight(1f))
        Column(horizontalAlignment = Alignment.End) {
            entries.groupBy { it.currency }.forEach { (code, rows) ->
                val currency = Currency.valueOf(code)
                val income = sum(rows, EntryType.INCOME)
                val expense = sum(rows, EntryType.EXPENSE)
                val totals = listOfNotNull(
                    "收 ${currency.format(income)}".takeIf { income.signum() != 0 },
                    "支 ${currency.format(expense)}".takeIf { expense.signum() != 0 },
                ).joinToString("   ").ifEmpty { "${rows.size} 笔转账" }
                Text(if (code == "CNY") totals else "$totals $code", color = ledgerMuted, fontSize = 11.sp,
                    lineHeight = 15.sp)
            }
        }
    }
}

@Composable
private fun LedgerLine(accounts: Map<String, Account>, row: LedgerRow, entry: Entry) {
    val kind = EntryType.fromWire(entry.type)
    val category = kind.categories.firstOrNull { it.id == entry.category }?.label
    val label = category ?: kind.label
    val from = accounts[entry.accountId]?.name.orEmpty()
    val to = accounts[entry.toAccountId]?.name
    val source = row.record.origin?.let(Source::fromKey)?.title
    val color = when (kind) {
        EntryType.INCOME -> ledgerJade
        EntryType.EXPENSE -> ledgerClay
        EntryType.TRANSFER -> ledgerMuted
    }
    val prefix = when (kind) {
        EntryType.INCOME -> "+"
        EntryType.EXPENSE -> "−"
        EntryType.TRANSFER -> ""
    }
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically,
    ) {
        CategoryMark(entry.category.ifEmpty { "transfer" }, 35.dp)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(1.dp)) {
            Text(entry.note.ifBlank { label }, color = ledgerInk, fontSize = 14.sp, fontWeight = FontWeight.SemiBold,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull(category.takeIf { entry.note.isNotBlank() }, if (to == null) from else "$from → $to",
                source).joinToString(" · "), color = ledgerMuted, fontSize = 11.sp, maxLines = 1,
                overflow = TextOverflow.Ellipsis)
        }
        Column(horizontalAlignment = Alignment.End) {
            Text(prefix + Currency.valueOf(entry.currency).format(entry.amountMinor), color = color,
                fontWeight = FontWeight.SemiBold, fontSize = 16.sp,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"))
            Text(entry.currency, color = ledgerMuted, style = MaterialTheme.typography.labelSmall)
        }
    }
}

private fun sum(entries: List<Entry>, type: EntryType): BigInteger =
    entries.filter { it.type == type.wire }.fold(BigInteger.ZERO) { total, item ->
        total + BigInteger.valueOf(item.amountMinor)
    }
