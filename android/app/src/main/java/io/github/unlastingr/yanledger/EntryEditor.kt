package io.github.unlastingr.yanledger

import android.app.DatePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntryEditor(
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
    var keypadVisible by remember(target) { mutableStateOf(entry == null && candidate == null) }
    var error by remember(target) { mutableStateOf<String?>(null) }
    var working by remember(target) { mutableStateOf(false) }
    var removePrompt by remember(target) { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val noteFocus = remember { FocusRequester() }
    val currency = Currency.valueOf(choices[account]?.currency ?: "CNY")

    fun chooseAccount(id: String) {
        if (choices[account]?.currency != choices[id]?.currency) amount = ""
        if (account != id) to = ""
        account = id
    }

    fun chooseDate() {
        focus.clearFocus()
        val initial = runCatching { LocalDate.parse(date) }.getOrDefault(LocalDate.now())
        DatePickerDialog(context, { _, year, month, day ->
            date = LocalDate.of(year, month + 1, day).toString()
        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
    }

    fun perform(action: suspend () -> Unit) {
        working = true
        scope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                error = e.message
            } catch (_: Exception) {
                error = "本机保存失败，请重试"
            } finally {
                working = false
            }
        }
    }

    BackHandler(enabled = !removePrompt) {
        if (!working) {
            if (keypadVisible) keypadVisible = false else dismiss()
        }
    }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        topBar = {
            TopAppBar(
                title = { Text(if (candidate != null) "核对草稿" else if (entry == null) "记一笔" else "编辑账单") },
                navigationIcon = {
                    IconButton(onClick = dismiss, enabled = !working) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (entry != null || candidate != null) {
                        TextButton(enabled = !working, onClick = { removePrompt = true }) {
                            Text(if (candidate == null) "删除" else "丢弃")
                        }
                    }
                },
            )
        },
        bottomBar = {
            Surface(shadowElevation = 3.dp) {
                Column(Modifier.navigationBarsPadding().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    if (keypadVisible) {
                        AmountKeypad(
                            currency = currency,
                            amount = amount,
                            key = { amount = updateAmount(amount, it, currency) },
                            account = { modifier ->
                                Choice(if (type == EntryType.TRANSFER) "转出" else "账户", "",
                                    choices.map { (id, value) -> id to "${value.name} · ${value.currency}" },
                                    modifier = modifier, compact = true, select = ::chooseAccount)
                            },
                            date = ::chooseDate,
                            note = { keypadVisible = false; noteFocus.requestFocus() },
                            collapse = { keypadVisible = false },
                        )
                    }
                    error?.let { Text(it, Modifier.padding(bottom = 6.dp), color = MaterialTheme.colorScheme.error) }
                    Button(
                        enabled = !working,
                        modifier = Modifier.fillMaxWidth().testTag("entry_save"),
                        onClick = {
                            perform {
                                val kind = requireNotNull(type) { "请选择收支方向" }
                                val minor = requireNotNull(currency.parseMinor(amount.removeSuffix("."))) { "金额格式不符合该币种" }
                                focus.clearFocus()
                                keyboard?.hide()
                                save(Entry(kind.wire, minor, currency.name, account, to, category, date, note.trim()))
                            }
                        },
                    ) { Text(if (candidate != null) "确认入账" else "保存账单") }
                }
            }
        },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (candidate != null) {
                Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    val source = Source.fromKey(candidate.source)?.title.orEmpty()
                    val channel = Channel.entries.first { it.key == candidate.channel }.title
                    Text("$source · $channel · v${candidate.ruleVersion}", style = MaterialTheme.typography.labelLarge)
                    candidate.occurredAt?.let { Text(it.replace('T', ' '), style = MaterialTheme.typography.bodySmall) }
                    if (target.draft?.possibleDuplicate == true) {
                        Text("疑似重复，请核对同类交易", color = MaterialTheme.colorScheme.error)
                    } else if (candidate.incomplete) {
                        Text("请补齐未识别的字段", color = MaterialTheme.colorScheme.error)
                    }
                }
            }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                EntryType.entries.forEach { choice ->
                    FilterChip(
                        selected = type == choice,
                        onClick = {
                            if (type != choice) {
                                type = choice
                                category = suggested?.id?.takeIf { id -> choice.categories.any { it.id == id } }.orEmpty()
                                to = ""
                            }
                        },
                        modifier = Modifier.weight(1f).testTag("entry_type_${choice.wire}"),
                        label = { Text(choice.label) },
                    )
                }
            }
            Surface(
                onClick = {
                    focus.clearFocus()
                    keypadVisible = true
                },
                modifier = Modifier.fillMaxWidth().testTag("entry_amount"),
                shape = MaterialTheme.shapes.large,
                color = MaterialTheme.colorScheme.surfaceVariant,
            ) {
                Row(
                    Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("金额 · ${currency.name}", style = MaterialTheme.typography.labelLarge)
                    Text(amount.ifBlank { "0" }, Modifier.testTag("entry_amount_value"),
                        style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold)
                }
            }
            val categories = type?.categories.orEmpty()
            if (categories.isNotEmpty()) {
                Column {
                    Text("分类", style = MaterialTheme.typography.labelLarge)
                    Row(Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        categories.forEach { item ->
                            FilterChip(selected = category == item.id, onClick = { category = item.id },
                                modifier = Modifier.testTag("entry_category_${item.id}"),
                                label = { Text(item.label) })
                        }
                    }
                    if (suggested?.id == category) Text("按商户名称建议", style = MaterialTheme.typography.bodySmall)
                }
            }
            HorizontalDivider()
            Choice(if (type == EntryType.TRANSFER) "转出账户" else "账户", choices[account]?.name.orEmpty(),
                choices.map { (id, value) -> id to "${value.name} · ${value.currency}" }) {
                if (choices[account]?.currency != choices[it]?.currency) amount = ""
                if (account != it) to = ""
                account = it
            }
            if (type == EntryType.TRANSFER) {
                Choice("转入账户", choices[to]?.name ?: "请选择",
                    choices.filter { (id, value) -> id != account && value.currency == currency.name }
                        .map { (id, value) -> id to value.name }) { to = it }
            }
            OutlinedTextField(
                date, { date = it.take(10) },
                Modifier.fillMaxWidth().testTag("entry_date").onFocusChanged { if (it.isFocused) keypadVisible = false },
                label = { Text("日期 YYYY-MM-DD") },
                singleLine = true,
                trailingIcon = {
                    TextButton(onClick = ::chooseDate) { Text("日历") }
                },
            )
            OutlinedTextField(
                note, { note = it.take(480) },
                Modifier.fillMaxWidth().testTag("entry_note").focusRequester(noteFocus).onFocusChanged { if (it.isFocused) keypadVisible = false },
                label = { Text("备注") }, maxLines = 3,
            )
        }
    }
    if (removePrompt) {
        val draft = target.draft != null
        AlertDialog(
            onDismissRequest = { removePrompt = false },
            title = { Text(if (draft) "丢弃草稿？" else "删除这笔账单？") },
            text = { Text(if (draft) "该草稿将从待确认列表移除。" else "账户余额会随账单更新。") },
            confirmButton = {
                Button(onClick = {
                    removePrompt = false
                    perform(remove)
                }) { Text(if (draft) "确认丢弃" else "确认删除") }
            },
            dismissButton = { TextButton(onClick = { removePrompt = false }) { Text("取消") } },
        )
    }
}

@Composable
private fun AmountKeypad(
    currency: Currency,
    amount: String,
    key: (String) -> Unit,
    account: @Composable (Modifier) -> Unit,
    date: () -> Unit,
    note: () -> Unit,
    collapse: () -> Unit,
) {
    Column(Modifier.testTag("amount_keypad")) {
        Row(Modifier.fillMaxWidth()) {
            account(Modifier.weight(1f))
            KeypadAction("日期", Modifier.weight(1f), onClick = date)
            KeypadAction("备注", Modifier.weight(1f).testTag("amount_note"), onClick = note)
            KeypadAction("清空", Modifier.weight(1f), enabled = amount.isNotEmpty(), onClick = { key("clear") })
            KeypadAction("收起", Modifier.weight(1f).testTag("amount_collapse"), onClick = collapse)
        }
        val rows = listOf(listOf("1", "2", "3"), listOf("4", "5", "6"),
            listOf("7", "8", "9"), listOf(".", "0", "backspace"))
        rows.forEach { line ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                line.forEach { value ->
                    val label = if (value == "backspace") "退格" else value
                    TextButton(
                        enabled = value != "." || currency.digits != 0,
                        onClick = { key(value) },
                        modifier = Modifier.weight(1f).height(48.dp).testTag("amount_key_$value")
                            .semantics { contentDescription = label },
                    ) {
                        Text(if (value == "backspace") "⌫" else value, style = MaterialTheme.typography.titleLarge)
                    }
                }
            }
        }
    }
}

@Composable
private fun KeypadAction(label: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = modifier, enabled = enabled, contentPadding = PaddingValues(0.dp)) {
        Text(label)
    }
}

internal fun updateAmount(amount: String, key: String, currency: Currency): String = when {
    key == "clear" -> ""
    key == "backspace" -> amount.dropLast(1)
    key == "." && currency.digits > 0 && '.' !in amount -> amount.ifEmpty { "0" } + "."
    key.length == 1 && key[0] in '0'..'9' -> {
        val digitLimit = if ('.' in amount) currency.digits else MAX_AMOUNT.toString().length - currency.digits
        if (amount == "0") key else if (amount.substringAfterLast('.').length < digitLimit) amount + key else amount
    }
    else -> amount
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
private fun <T> Choice(
    label: String,
    current: String,
    options: List<Pair<T, String>>,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
    select: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box(modifier) {
        if (compact) {
            KeypadAction(label, Modifier.fillMaxWidth(), enabled = options.isNotEmpty()) { expanded = true }
        } else {
            OutlinedButton(onClick = { expanded = true }, enabled = options.isNotEmpty(),
                modifier = Modifier.fillMaxWidth()) { Text("$label · $current") }
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            options.forEach { (id, name) ->
                DropdownMenuItem(text = { Text(name) }, onClick = { select(id); expanded = false })
            }
        }
    }
}
