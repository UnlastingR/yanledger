package io.github.unlastingr.yanledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@Composable
internal fun EntryDialog(
    target: EditTarget,
    accounts: Map<String, Account>,
    dismiss: () -> Unit,
    save: suspend (Entry) -> Unit,
    remove: suspend () -> Unit,
) {
    val entry = target.row?.record?.entry
    val candidate = target.draft?.candidate
    val choices = if (candidate == null) accounts else accounts.filterValues { it.currency == "CNY" }
    val suggested = candidate?.suggestedCategory()
    var type by remember(target) {
        mutableStateOf((entry?.type ?: candidate?.direction)?.let(EntryType::fromWire)
            ?: EntryType.EXPENSE.takeIf { candidate == null })
    }
    var account by remember(target) { mutableStateOf(entry?.accountId ?: CASH_ID) }
    var to by remember(target) { mutableStateOf(entry?.toAccountId.orEmpty()) }
    var category by remember(target) { mutableStateOf(entry?.category ?: suggested?.id.orEmpty()) }
    var amount by remember(target) {
        mutableStateOf(entry?.let { Currency.valueOf(it.currency).format(it.amountMinor) }
            ?: candidate?.amountMinor?.let { Currency.CNY.format(it) }.orEmpty())
    }
    var date by remember(target) {
        mutableStateOf(entry?.date ?: candidate?.occurredAt?.substringBefore('T')
            ?: LocalDate.now().toString().takeIf { candidate == null }.orEmpty())
    }
    var note by remember(target) { mutableStateOf(entry?.note ?: candidate?.merchant.orEmpty()) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    var working by remember(target) { mutableStateOf(false) }
    var removePrompt by remember(target) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val currency = Currency.valueOf(choices[account]?.currency ?: "CNY")
    fun perform(action: suspend () -> Unit) {
        working = true
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (e: IllegalArgumentException) { error = e.message }
            catch (_: Exception) { error = "本机保存失败，请重试" }
            finally { working = false }
        }
    }
    AlertDialog(
        onDismissRequest = { if (!working) dismiss() },
        title = { Text(if (candidate != null) "核对交易草稿" else if (entry == null) "记一笔" else "编辑账单") },
        text = {
            Column(Modifier.heightIn(max = 450.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (candidate != null) {
                    Text("${Source.fromKey(candidate.source)?.title} · 规则 v${candidate.ruleVersion}")
                    if (target.draft?.possibleDuplicate == true) Text("疑似重复，确认前请核对", color = MaterialTheme.colorScheme.error)
                }
                Choice("类型", type?.label ?: "选择收支方向", EntryType.entries.map { it to it.label }) {
                    type = it
                    category = ""
                    to = ""
                }
                OutlinedTextField(amount, { amount = it.take(24) }, Modifier.testTag("entry_amount"),
                    label = { Text("金额 ${currency.name}") }, singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
                Choice(if (type == EntryType.TRANSFER) "转出账户" else "账户", choices[account]?.name.orEmpty(),
                    choices.map { (id, value) -> id to "${value.name} · ${value.currency}" }) {
                    if (choices[account]?.currency != choices[it]?.currency) amount = ""
                    account = it
                    to = ""
                }
                if (type == EntryType.TRANSFER) {
                    Choice("转入账户", choices[to]?.name ?: "请选择",
                        choices.filter { (id, value) -> id != account && value.currency == currency.name }
                            .map { (id, value) -> id to value.name }) { to = it }
                } else if (type != null) {
                    val categories = type!!.categories
                    Choice("分类", categories.firstOrNull { it.id == category }?.label ?: "请选择",
                        categories.map { it.id to it.label }) { category = it }
                    if (suggested?.id == category) Text("按商户名称建议分类，可修改", style = MaterialTheme.typography.bodySmall)
                }
                OutlinedTextField(date, { date = it.take(10) }, label = { Text("日期 YYYY-MM-DD") }, singleLine = true)
                OutlinedTextField(note, { note = it.take(480) }, Modifier.testTag("entry_note"), label = { Text("备注") }, maxLines = 3)
                error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
        },
        dismissButton = {
            Row {
                if (target.row != null || target.draft != null) {
                    TextButton(enabled = !working, onClick = { removePrompt = true }) {
                        Text(if (target.draft == null) "删除" else "丢弃")
                    }
                }
                TextButton(enabled = !working, onClick = dismiss) { Text("取消") }
            }
        },
        confirmButton = {
            Button(enabled = !working, onClick = { perform {
                val kind = requireNotNull(type) { "请选择收支方向" }
                val minor = requireNotNull(currency.parseMinor(amount)) { "金额格式不符合该币种" }
                save(Entry(kind.wire, minor, currency.name, account, to, category, date, note.trim()))
            } }) { Text(if (target.draft != null) "确认入账" else "保存账单") }
        },
    )
    if (removePrompt) {
        val draft = target.draft != null
        AlertDialog(onDismissRequest = { removePrompt = false },
            title = { Text(if (draft) "丢弃草稿？" else "删除这笔账单？") },
            text = { Text(if (draft) "该草稿将从待确认列表移除。" else "账户余额会随账单更新。") },
            confirmButton = { Button(onClick = {
                removePrompt = false
                perform(remove)
            }) { Text(if (draft) "确认丢弃" else "确认删除") } },
            dismissButton = { TextButton(onClick = { removePrompt = false }) { Text("取消") } },
        )
    }
}

@Composable
internal fun AccountDialog(dismiss: () -> Unit, save: suspend (String, Currency) -> Unit) {
    var name by remember { mutableStateOf("") }
    var currency by remember { mutableStateOf(Currency.CNY) }
    var error by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    AlertDialog(onDismissRequest = { if (!saving) dismiss() }, title = { Text("添加账户") },
        text = { Column {
            OutlinedTextField(name, { name = it.take(64) }, label = { Text("账户名称") }, singleLine = true)
            Choice("币种", currency.label, Currency.entries.map { it to "${it.name} · ${it.label}" }) { currency = it }
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        } },
        confirmButton = { Button(enabled = !saving, onClick = {
            saving = true
            scope.launch {
                try { save(name, currency) }
                catch (e: CancellationException) { throw e }
                catch (e: IllegalArgumentException) { error = e.message }
                catch (_: Exception) { error = "本机保存失败，请重试" }
                finally { saving = false }
            }
        }) { Text("保存账户") } },
        dismissButton = { TextButton(onClick = dismiss, enabled = !saving) { Text("取消") } },
    )
}

@Composable
private fun <T> Choice(label: String, current: String, options: List<Pair<T, String>>, select: (T) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box {
        OutlinedButton(onClick = { expanded = true }, enabled = options.isNotEmpty(), modifier = Modifier.fillMaxWidth()) {
            Text("$label · $current")
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { select(id); expanded = false })
            }
        }
    }
}
