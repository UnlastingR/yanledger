package io.github.unlastingr.yanledger

import android.app.DatePickerDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private enum class EditorField { NOTE, DATE }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun EntryEditor(
    target: EditTarget,
    accounts: Map<String, Account>,
    dismiss: () -> Unit,
    save: suspend (Entry, Boolean) -> Unit,
    remove: suspend () -> Unit,
) {
    val entry = target.row?.record?.entry
    val candidate = target.draft?.candidate
    val choices = if (candidate == null) accounts else accounts.filterValues { it.currency == "CNY" }
    val suggested = candidate?.suggestedCategory()
    val canContinue = entry == null && candidate == null
    var type by remember(target) {
        mutableStateOf((entry?.type ?: candidate?.direction)?.let(EntryType::fromWire)
            ?: EntryType.EXPENSE.takeIf { candidate == null })
    }
    var account by remember(target) { mutableStateOf(entry?.accountId ?: CASH_ID) }
    var to by remember(target) { mutableStateOf(entry?.toAccountId.orEmpty()) }
    var category by remember(target) {
        mutableStateOf(entry?.category ?: suggested?.id
            ?: EntryType.EXPENSE.categories.first().id.takeIf { candidate == null }.orEmpty())
    }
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
    var field by remember(target) { mutableStateOf<EditorField?>(null) }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val currency = Currency.valueOf(choices[account]?.currency ?: "CNY")
    val fromOptions = choices.map { (id, value) -> id to "${value.name} · ${value.currency}" }
    val toOptions = choices.filter { (id, value) -> id != account && value.currency == currency.name }
        .map { (id, value) -> id to value.name }

    fun chooseAccount(id: String) {
        if (choices[account]?.currency != choices[id]?.currency) amount = ""
        if (account != id) to = ""
        account = id
    }

    fun perform(action: suspend () -> Unit) {
        if (working) return
        working = true
        error = null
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

    fun submit(again: Boolean) = perform {
        val kind = requireNotNull(type) { "请选择收支方向" }
        val minor = requireNotNull(currency.parseMinor(amount.removeSuffix("."))) { "金额格式不符合该币种" }
        focus.clearFocus()
        keyboard?.hide()
        save(Entry(kind.wire, minor, currency.name, account, to, category, date, note.trim()), again)
        if (again) {
            amount = ""
            note = ""
        }
    }

    val title = when {
        candidate != null -> "核对草稿"
        entry != null -> "编辑账单"
        else -> "记一笔"
    }
    BackHandler(enabled = field == null && !removePrompt) { if (!working) dismiss() }
    Scaffold(
        modifier = Modifier.fillMaxSize().imePadding(),
        containerColor = ledgerPaper,
        topBar = {
            Column {
                TopAppBar(
                    title = { Text(title, fontWeight = FontWeight.SemiBold) },
                    colors = TopAppBarDefaults.topAppBarColors(containerColor = ledgerPaper),
                    navigationIcon = {
                        IconButton(onClick = dismiss, enabled = !working) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                        }
                    },
                    actions = {
                        if (!canContinue) {
                            TextButton(enabled = !working, onClick = { removePrompt = true }) {
                                Text(if (candidate == null) "删除" else "丢弃", color = ledgerClay)
                            }
                        }
                    },
                )
                EditorTabs(type, enabled = !working) { choice ->
                    if (type != choice) {
                        type = choice
                        category = suggested?.id?.takeIf { id -> choice.categories.any { it.id == id } }
                            ?: choice.categories.firstOrNull()?.id?.takeIf { candidate == null }.orEmpty()
                        to = ""
                    }
                }
            }
        },
        bottomBar = {
            Surface(color = ledgerIvory, shadowElevation = 2.dp) {
                Column(Modifier.fillMaxWidth().navigationBarsPadding()) {
                    Row(
                        Modifier.fillMaxWidth().padding(start = 12.dp, end = 15.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        DockField("备注", note.ifBlank { "添加备注" }, Modifier.weight(1f).testTag("amount_note"),
                            enabled = !working) { field = EditorField.NOTE }
                        Column(horizontalAlignment = Alignment.End, modifier = Modifier.padding(vertical = 5.dp)) {
                            Text(currency.name, style = MaterialTheme.typography.labelSmall, color = ledgerMuted)
                            Text(amount.ifBlank { "0" }, Modifier.widthIn(max = 176.dp)
                                .horizontalScroll(rememberScrollState()).testTag("entry_amount_value"),
                                color = ledgerInk, fontWeight = FontWeight.SemiBold,
                                fontSize = if (amount.length > 11) 20.sp else 29.sp,
                                style = MaterialTheme.typography.titleLarge.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1)
                        }
                    }
                    HorizontalDivider(color = ledgerRule)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                        Choice(if (type == EntryType.TRANSFER) "转出" else "账户", choices[account]?.name.orEmpty(),
                            fromOptions, Modifier.weight(1f).testTag("entry_from"), dock = true, select = ::chooseAccount)
                        if (type == EntryType.TRANSFER) {
                            Choice("转入", choices[to]?.name ?: "请选择", toOptions,
                                Modifier.weight(1f).testTag("entry_to"), dock = true) { to = it }
                        }
                        DockField("日期", date.ifBlank { "请选择" }, Modifier.weight(1f).testTag("amount_date"),
                            enabled = !working) { field = EditorField.DATE }
                    }
                    error?.let { Text(it, Modifier.padding(horizontal = 16.dp, vertical = 5.dp), color = ledgerClay,
                        style = MaterialTheme.typography.bodySmall) }
                    AmountKeypad(
                        editableDecimal = currency.digits != 0, enabled = !working,
                        key = { amount = updateAmount(amount, it, currency) },
                        continueEntry = if (canContinue) ({ submit(true) }) else null,
                        saveLabel = if (candidate != null) "确认入账" else "保存",
                        save = { submit(false) },
                    )
                }
            }
        },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            if (candidate != null) DraftStrip(candidate, target.draft?.possibleDuplicate == true)
            if (type == EntryType.TRANSFER) {
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 15.dp)) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CategoryMark("transfer", 40.dp)
                        Text("同币种账户间转账", style = MaterialTheme.typography.titleSmall, color = ledgerInk)
                    }
                    Choice("转出账户", choices[account]?.name.orEmpty(), fromOptions, select = ::chooseAccount)
                    Choice("转入账户", choices[to]?.name ?: "请选择", toOptions) { to = it }
                }
            } else {
                val categories = type?.categories.orEmpty()
                if (categories.isNotEmpty()) {
                    CategoryGrid(categories, category, enabled = !working, suggested = suggested?.id == category,
                        compact = candidate != null && LocalConfiguration.current.screenHeightDp < 660) { category = it }
                } else {
                    Text("请选择收支方向", Modifier.padding(18.dp), color = ledgerMuted,
                        style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }

    field?.let { active ->
        EditorFieldDialog(active, if (active == EditorField.NOTE) note else date, dismiss = { field = null }) {
            if (active == EditorField.NOTE) note = it else date = it
            field = null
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
private fun EditorTabs(type: EntryType?, enabled: Boolean, choose: (EntryType) -> Unit) {
    Row(Modifier.fillMaxWidth().selectableGroup().background(ledgerPaper)) {
        EntryType.entries.forEach { choice ->
            val selected = type == choice
            Column(
                Modifier.weight(1f).height(45.dp).testTag("entry_type_${choice.wire}")
                    .selectable(selected, enabled = enabled, role = Role.Tab, onClick = { choose(choice) }),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    Text(choice.label, fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                        color = if (selected) ledgerJade else ledgerMuted, fontSize = 16.sp)
                }
                Box(Modifier.fillMaxWidth(.40f).height(3.dp)
                    .background(if (selected) ledgerJade else Color.Transparent, RoundedCornerShape(4.dp)))
            }
        }
    }
    HorizontalDivider(color = ledgerRule)
}

@Composable
private fun CategoryGrid(
    categories: List<Category>,
    active: String,
    enabled: Boolean,
    suggested: Boolean,
    compact: Boolean,
    pick: (String) -> Unit,
) {
    val gap = if (compact) 2.dp else 5.dp
    LazyVerticalGrid(
        columns = GridCells.Fixed(4),
        modifier = Modifier.fillMaxSize().selectableGroup().testTag("entry_categories"),
        contentPadding = PaddingValues(horizontal = 9.dp, vertical = if (compact) 4.dp else 10.dp),
        verticalArrangement = Arrangement.spacedBy(gap),
    ) {
        items(categories, key = { it.id }) { item ->
            val selected = active == item.id
            Column(
                Modifier.fillMaxWidth().testTag("entry_category_${item.id}")
                    .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = { pick(item.id) })
                    .padding(vertical = gap),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(gap),
            ) {
                CategoryMark(item.id, if (compact) 32.dp else 40.dp, selected)
                Text(item.label, fontSize = 12.sp, lineHeight = 15.sp, maxLines = 1,
                    color = if (selected) ledgerJade else ledgerInk,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
            }
        }
        if (suggested) {
            item(span = { androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan) }) {
                Text("按商户名称建议", Modifier.padding(start = 9.dp, top = 6.dp),
                    color = ledgerMuted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}

@Composable
private fun DraftStrip(candidate: Candidate, duplicate: Boolean) {
    val source = Source.fromKey(candidate.source)?.title.orEmpty()
    val channel = Channel.entries.first { it.key == candidate.channel }.title
    Column(
        Modifier.fillMaxWidth().background(if (duplicate) Color(0xFFFFEADC) else Color(0xFFE8F1EB))
            .padding(horizontal = 15.dp, vertical = 7.dp),
        verticalArrangement = Arrangement.spacedBy(1.dp),
    ) {
        Text("$source · $channel · v${candidate.ruleVersion}", color = ledgerInk,
            fontWeight = FontWeight.SemiBold, style = MaterialTheme.typography.labelMedium)
        candidate.occurredAt?.let { Text(it.replace('T', ' '), color = ledgerMuted, fontSize = 11.sp) }
        if (duplicate || candidate.incomplete) {
            Text(if (duplicate) "疑似重复，请核对同类交易" else "请补齐未识别的字段",
                color = ledgerClay, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun DockField(label: String, value: String, modifier: Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Column(
        modifier.heightIn(min = 42.dp).clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(vertical = 4.dp, horizontal = 4.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(label, fontSize = 10.sp, lineHeight = 12.sp, color = ledgerMuted)
        Text(value, fontSize = 13.sp, lineHeight = 16.sp, color = ledgerInk,
            fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
private fun AmountKeypad(
    editableDecimal: Boolean,
    enabled: Boolean,
    key: (String) -> Unit,
    continueEntry: (() -> Unit)?,
    saveLabel: String,
    save: () -> Unit,
) {
    val height = if (LocalConfiguration.current.screenHeightDp < 660) 45.dp else 52.dp
    val gap = 1.dp
    Row(Modifier.fillMaxWidth().testTag("amount_keypad").background(ledgerRule).padding(top = gap),
        horizontalArrangement = Arrangement.spacedBy(gap)) {
        Column(Modifier.weight(3f), verticalArrangement = Arrangement.spacedBy(gap)) {
            for (row in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf(".", "0", "00"))) {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
                    row.forEach { value ->
                        EditorKey(value, height, Modifier.weight(1f).testTag("amount_key_$value"),
                            enabled && (value != "." || editableDecimal), ledgerPaper, ledgerInk, numeric = true) {
                            key(value)
                        }
                    }
                }
            }
        }
        Column(Modifier.weight(1.03f), verticalArrangement = Arrangement.spacedBy(gap)) {
            EditorKey("⌫", height, Modifier.testTag("amount_key_backspace").semantics { contentDescription = "退格" },
                enabled, ledgerIvory, ledgerInk) { key("backspace") }
            EditorKey("清空", height, Modifier.testTag("amount_clear"), enabled, ledgerIvory, ledgerInk) { key("clear") }
            if (continueEntry != null) {
                EditorKey("再记", height, Modifier.testTag("entry_again"), enabled, Color(0xFFDCEDE3), ledgerNight,
                    onClick = continueEntry)
            }
            EditorKey(saveLabel, if (continueEntry == null) height * 2 + gap else height,
                Modifier.testTag("entry_save"), enabled, ledgerJade, Color.White, onClick = save)
        }
    }
}

@Composable
private fun EditorKey(label: String, height: Dp, modifier: Modifier, enabled: Boolean,
    background: Color, foreground: Color, numeric: Boolean = false, onClick: () -> Unit) {
    Box(
        modifier.fillMaxWidth().height(height).background(background)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = if (numeric) 23.sp else 14.sp,
            color = if (enabled) foreground else foreground.copy(alpha = .40f),
            fontWeight = if (numeric) FontWeight.Medium else FontWeight.SemiBold)
    }
}

@Composable
private fun EditorFieldDialog(field: EditorField, original: String, dismiss: () -> Unit, apply: (String) -> Unit) {
    var value by remember(field, original) { mutableStateOf(original) }
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val isNote = field == EditorField.NOTE
    val label = if (isNote) "备注" else "账单日期"
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text(label) },
        text = {
            Column {
                OutlinedTextField(
                    value, { value = it.take(if (isNote) 480 else 10) },
                    Modifier.fillMaxWidth().testTag(if (isNote) "entry_note" else "entry_date"),
                    label = { Text(if (isNote) "备注" else "YYYY-MM-DD") }, singleLine = !isNote,
                    maxLines = if (isNote) 3 else 1,
                )
                if (!isNote) {
                    TextButton(onClick = {
                        focus.clearFocus()
                        keyboard?.hide()
                        val initial = runCatching { LocalDate.parse(value) }.getOrDefault(LocalDate.now())
                        DatePickerDialog(context, { _, year, month, day ->
                            value = LocalDate.of(year, month + 1, day).toString()
                        }, initial.year, initial.monthValue - 1, initial.dayOfMonth).show()
                    }) { Text("日历") }
                }
            }
        },
        confirmButton = {
            Button(enabled = isNote || isLedgerDate(value), onClick = {
                focus.clearFocus()
                keyboard?.hide()
                apply(value)
            }) { Text(if (isNote) "应用备注" else "应用日期") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

internal fun updateAmount(amount: String, key: String, currency: Currency): String = when {
    key == "clear" -> ""
    key == "backspace" -> amount.dropLast(1)
    key == "00" -> updateAmount(updateAmount(amount, "0", currency), "0", currency)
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
    dock: Boolean = false,
    select: (T) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    androidx.compose.foundation.layout.Box(modifier) {
        if (dock) {
            DockField(label, current, Modifier.fillMaxWidth(), enabled = options.isNotEmpty()) { expanded = true }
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
