package io.github.unlastingr.yanledger

import android.app.Activity
import android.content.Intent
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsTopHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountBox
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.math.BigInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class Tab(val title: String, val icon: ImageVector) {
    LEDGER("账单", Icons.AutoMirrored.Filled.List),
    DRAFTS("待确认", Icons.Default.Edit),
    ACCOUNTS("账户", Icons.Default.AccountBox),
    SETTINGS("设置", Icons.Default.Settings),
}

private enum class SettingsSection(val title: String) {
    INPUTS("识别入口"), RULES("规则管理"), ARCHIVE("账本文件"), SYNC("同步"),
}

internal data class EditTarget(val row: LedgerRow? = null, val draft: DraftRow? = null)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LedgerApp(app: InkApplication, shares: MutableStateFlow<SharedText?>, access: StateFlow<Access>) {
    val snapshot by app.repository.snapshots.collectAsStateWithLifecycle(initialValue = LedgerSnapshot())
    val incoming by shares.collectAsStateWithLifecycle()
    val permission by access.collectAsStateWithLifecycle()
    val snack = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    var tab by rememberSaveable { mutableStateOf(Tab.LEDGER) }
    var settingsSection by rememberSaveable { mutableStateOf(SettingsSection.INPUTS) }
    val ledgerPosition = rememberLazyListState()
    var editor by remember { mutableStateOf<EditTarget?>(null) }
    var addAccount by remember { mutableStateOf(false) }
    val activity = LocalContext.current as? Activity
    SideEffect {
        activity?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).isAppearanceLightStatusBars =
                tab != Tab.LEDGER || editor != null
        }
    }

    suspend fun importText(text: String): String {
        val result = withContext(Dispatchers.Default) { app.recognition.sharedText(text) }
            ?: return "没有识别到可用交易，请核对分享内容或手工记账"
        return if (app.repository.capture(result)) "已加入待确认" else "已处理过同一交易编号"
    }

    LaunchedEffect(incoming) {
        val request = incoming ?: return@LaunchedEffect
        tab = Tab.DRAFTS
        val message = safely { importText(request.text) }
        // Clear the raw share on cancellation or recreation as well as on success.
        if (message != null) scope.launch { snack.showSnackbar(message) }
        shares.compareAndSet(request, null)
    }

    MaterialTheme(colorScheme = lightColorScheme(
        primary = ledgerJade, primaryContainer = Color(0xFFD9EEE3), onPrimaryContainer = ledgerNight,
        secondary = ledgerJade, background = ledgerPaper, onBackground = ledgerInk, surfaceContainer = ledgerIvory,
        surface = ledgerPaper, onSurface = ledgerInk, surfaceVariant = Color(0xFFE9EEE5), onSurfaceVariant = ledgerMuted,
        secondaryContainer = Color(0xFFDCEDE3), onSecondaryContainer = ledgerNight, error = ledgerClay,
        outlineVariant = ledgerRule,
    )) {
        val target = editor
        if (target != null) {
            EntryEditor(target, snapshot.accounts, dismiss = { editor = null }, save = { entry, again ->
                app.repository.saveEntry(target.row, entry, target.draft)
                snack.currentSnackbarData?.dismiss()
                if (!again) {
                    editor = null
                    tab = Tab.LEDGER
                }
                if (target.row == null) ledgerPosition.requestScrollToItem(0)
            }, remove = {
                target.row?.let { app.repository.deleteEntry(it) }
                target.draft?.let { app.repository.discard(it) }
                editor = null
            })
        } else {
            Scaffold(
                topBar = {
                    if (tab == Tab.LEDGER) {
                        Box(Modifier.fillMaxWidth().windowInsetsTopHeight(WindowInsets.statusBars).background(ledgerNight))
                    } else {
                        TopAppBar(title = { Text(tab.title, fontWeight = FontWeight.SemiBold) })
                    }
                },
                bottomBar = { LedgerNavigation(tab) { tab = it } },
                snackbarHost = { SnackbarHost(snack) },
                floatingActionButton = {
                    if (tab == Tab.LEDGER) {
                        FloatingActionButton(
                            onClick = { editor = EditTarget() }, modifier = Modifier.size(54.dp).testTag("open_entry"),
                            containerColor = ledgerJade, contentColor = Color.White, shape = CircleShape,
                        ) { Icon(Icons.Default.Add, contentDescription = "记一笔", modifier = Modifier.size(26.dp)) }
                    }
                },
            ) { padding ->
                val body = Modifier.fillMaxSize().padding(padding)
                when (tab) {
                    Tab.LEDGER -> LedgerHome(snapshot, body, ledgerPosition) { editor = EditTarget(row = it) }
                    Tab.DRAFTS -> Drafts(snapshot, body, importText = { text ->
                        scope.launch { safely { importText(text) }?.let { snack.showSnackbar(it) } }
                    }, edit = { editor = EditTarget(draft = it) }, rules = {
                        settingsSection = SettingsSection.RULES
                        tab = Tab.SETTINGS
                    })
                    Tab.ACCOUNTS -> Accounts(snapshot, body) { addAccount = true }
                    Tab.SETTINGS -> RecognitionSettings(app, permission, body, snack, settingsSection) {
                        settingsSection = it
                    }
                }
            }
        }
        if (addAccount) AccountDialog(dismiss = { addAccount = false }, save = { name, currency ->
            app.repository.createAccount(name, currency)
            addAccount = false
        })
    }
}

@Composable
private fun LedgerNavigation(current: Tab, select: (Tab) -> Unit) {
    Surface(color = ledgerPaper) {
        Column {
            HorizontalDivider(color = ledgerRule)
            Row(Modifier.fillMaxWidth().navigationBarsPadding().height(55.dp).selectableGroup()) {
                Tab.entries.forEach { item ->
                    val selected = current == item
                    val color = if (selected) ledgerJade else ledgerMuted
                    Column(
                        Modifier.weight(1f).fillMaxHeight()
                            .selectable(selected, role = Role.Tab, onClick = { select(item) }),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
                    ) {
                        Icon(item.icon, contentDescription = null, modifier = Modifier.size(21.dp), tint = color)
                        Text(item.title, fontSize = 11.sp, color = color,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal)
                    }
                }
            }
        }
    }
}

@Composable
private fun Drafts(
    snapshot: LedgerSnapshot,
    modifier: Modifier,
    importText: (String) -> Unit,
    edit: (DraftRow) -> Unit,
    rules: () -> Unit,
) {
    var input by remember { mutableStateOf("") }
    LazyColumn(modifier.testTag("draft_list"), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${snapshot.drafts.size} 笔待确认", style = MaterialTheme.typography.titleMedium)
                OutlinedButton(onClick = rules) { Text("规则设置") }
            }
        }
        if (snapshot.drafts.isEmpty()) item { Text("暂无待确认草稿", Modifier.padding(vertical = 12.dp)) }
        items(snapshot.drafts, key = { it.id }) { row ->
            val candidate = row.candidate ?: return@items
            val source = Source.fromKey(candidate.source)?.title.orEmpty()
            val channel = Channel.entries.first { it.key == candidate.channel }.title
            val scenario = Scenario.entries.first { it.name.lowercase() == candidate.scenario }.title
            val amount = candidate.amountMinor?.let { Currency.CNY.format(it) + " CNY" } ?: "金额待填"
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text("$source · $channel", style = MaterialTheme.typography.labelLarge, color = ledgerJade)
                        Text("v${candidate.ruleVersion}", style = MaterialTheme.typography.labelMedium)
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Text(candidate.merchant ?: scenario, Modifier.weight(1f).padding(end = 12.dp),
                            style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(amount, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold)
                    }
                    Text(listOfNotNull(scenario, candidate.occurredAt?.replace('T', ' '),
                        candidate.cardTail?.let { "卡尾号 $it" }).joinToString(" · "),
                        style = MaterialTheme.typography.bodySmall)
                    if (row.possibleDuplicate) {
                        Surface(
                            color = Color(0xFFFFEDDA),
                            contentColor = Color(0xFF773F22),
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text("疑似重复，请核对已有草稿和账单", Modifier.fillMaxWidth().padding(8.dp),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    } else if (candidate.incomplete) Text("有字段待核对", color = ledgerClay)
                    Button(onClick = { edit(row) }, modifier = Modifier.align(Alignment.End)) { Text("核对草稿") }
                }
            }
        }
        item {
            OutlinedTextField(input, { input = it.take(MAX_TEXT_CHARS) }, Modifier.fillMaxWidth().testTag("recognition_input"),
                label = { Text("粘贴交易文字或银行短信") }, minLines = 2, maxLines = 5)
            Button(onClick = { importText(input); input = "" }, enabled = input.isNotBlank(),
                modifier = Modifier.padding(top = 8.dp)) { Text("识别文字") }
        }
    }
}

@Composable
private fun Accounts(snapshot: LedgerSnapshot, modifier: Modifier, add: () -> Unit) {
    LazyColumn(modifier, contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item { Button(onClick = add) { Text("添加账户") } }
        items(snapshot.accounts.entries.toList(), key = { it.key }) { (id, account) ->
            val balance = snapshot.entries.fold(BigInteger.ZERO) { total, (_, entry) ->
                total + BigInteger.valueOf(entry.accountImpact(id))
            }
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(account.name)
                    Text("${Currency.valueOf(account.currency).format(balance)} ${account.currency}")
                }
            }
        }
    }
}

@Composable
private fun RecognitionSettings(
    app: InkApplication,
    access: Access,
    modifier: Modifier,
    snack: SnackbarHostState,
    section: SettingsSection,
    setSection: (SettingsSection) -> Unit,
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val versions by app.rules.versions.collectAsStateWithLifecycle()
    val selected by app.enabledSources.collectAsStateWithLifecycle()
    val origins by app.ruleUpdates.origins.collectAsStateWithLifecycle()
    var ruleText by remember { mutableStateOf<String?>(null) }
    var editingOrigin by remember { mutableStateOf<Source?>(null) }
    var checkingOrigin by remember { mutableStateOf<Source?>(null) }

    fun checkOrigin(source: Source) {
        if (checkingOrigin != null) return
        checkingOrigin = source
        scope.launch {
            val message = try {
                safely {
                    val result = app.ruleUpdates.refresh(source)
                    if (result.changed) "已启用 ${source.title} v${result.version}"
                    else "${source.title} v${result.version} 已是当前版本"
                }
            } finally {
                checkingOrigin = null
            }
            message?.let { snack.showSnackbar(it) }
        }
    }
    fun change(action: () -> String) = scope.launch {
        safely { withContext(Dispatchers.IO) { action() } }?.let { snack.showSnackbar(it) }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") change {
            val text = requireNotNull(ctx.contentResolver.openInputStream(uri)) { "无法读取规则文件" }.use(::readRule)
            val updated = app.rules.install(text)
            "已启用 ${Source.fromKey(updated.source)?.title} v${updated.version}"
        }
    }
    LazyColumn(modifier.testTag("settings_list"), contentPadding = PaddingValues(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SettingsSection.entries.forEach { option ->
                    FilterChip(
                        selected = section == option,
                        onClick = { setSection(option) },
                        label = { Text(option.title) },
                    )
                }
            }
        }
        if (section == SettingsSection.INPUTS) {
            item {
                Text("页面识别", style = MaterialTheme.typography.titleLarge)
                Text(if (access.page) "系统已授权，仅处理下方启用的来源"
                    else "默认关闭。选定来源后可在系统中开启，只读取公开页面字段。")
                Text("受保护或未适配的页面，可以改用分享文字或手工记账。")
                OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }) {
                    Text("打开系统页面授权")
                }
            }
            items(Source.entries.filter { it.packageName != null && it != Source.TAOBAO }) { source ->
                SourceToggle(source, Channel.PAGE, selected, app)
            }
            item {
                HorizontalDivider()
                Text("交易通知", style = MaterialTheme.typography.titleLarge)
                Text(if (access.notification) "系统已授权，且只识别下方启用的交易通知"
                    else "默认关闭。启用后只在本机提取允许来源的交易字段。")
                OutlinedButton(onClick = { ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }) {
                    Text("打开系统通知授权")
                }
            }
            items(listOf(Source.WECHAT, Source.ALIPAY)) { source ->
                SourceToggle(source, Channel.NOTIFICATION, selected, app)
            }
            item { SmsSettings(app) }
        } else if (section == SettingsSection.ARCHIVE) {
            item { LedgerArchiveSettings(app.repository) }
        } else if (section == SettingsSection.SYNC) {
            item { SyncPanel(app) }
        } else {
            item {
                Text("识别规则", Modifier.testTag("rules"), style = MaterialTheme.typography.titleLarge)
                Text("从文件或自己的 HTTPS 规则源更新，保存后立即生效。可切回上一版或恢复内置。")
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(onClick = { picker.launch(arrayOf("application/json", "text/plain")) }) { Text("导入文件") }
                    OutlinedButton(onClick = { ruleText = "" }) { Text("粘贴规则") }
                }
            }
            items(Source.entries, key = { it.key }) { source ->
                val history = versions.getValue(source)
                Column {
                    Text("${source.title} · v${history.current.version}", fontWeight = FontWeight.Medium)
                    Row {
                        history.previous?.let { previous ->
                            TextButton(onClick = { change { app.rules.rollback(source); "已回退到 v${previous.version}" } }) {
                                Text("切回 v${previous.version}")
                            }
                        }
                        TextButton(onClick = { change { app.rules.reset(source); "已恢复内置规则" } }) { Text("恢复内置") }
                    }
                    val origin = origins[source]
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedButton(onClick = { editingOrigin = source }) {
                            Text(if (origin == null) "配置 HTTPS 源" else "编辑 HTTPS 源")
                        }
                        if (origin != null) {
                            OutlinedButton(enabled = checkingOrigin == null, onClick = { checkOrigin(source) }) {
                                Text(if (checkingOrigin == source) "校验中" else "检查更新")
                            }
                        }
                    }
                }
            }
        }
    }
    editingOrigin?.let { source ->
        RuleOriginDialog(source, origins[source], dismiss = { editingOrigin = null }, save = { url, key ->
            editingOrigin = null
            change {
                app.ruleUpdates.configure(source, url, key)
                "已保存 ${source.title} 的规则源，可手动检查更新"
            }
        }, disconnect = {
            editingOrigin = null
            change { app.ruleUpdates.disconnect(source); "已移除规则源，当前规则仍可使用" }
        })
    }
    ruleText?.let { text ->
        androidx.compose.material3.AlertDialog(
            onDismissRequest = { ruleText = null }, title = { Text("粘贴规则包") },
            text = { OutlinedTextField(text, { ruleText = it.take(MAX_RULE_BYTES + 1) },
                Modifier.testTag("rule_input"), label = { Text("规则 JSON") }, maxLines = 8) },
            confirmButton = { Button(enabled = text.isNotBlank(), onClick = {
                ruleText = null
                change {
                    val updated = app.rules.install(text)
                    "已启用 ${Source.fromKey(updated.source)?.title} v${updated.version}"
                }
            }) { Text("应用规则") } },
            dismissButton = { TextButton(onClick = { ruleText = null }) { Text("取消") } },
        )
    }
}

@Composable
private fun SourceToggle(source: Source, channel: Channel, selected: Set<Pair<Channel, Source>>, app: InkApplication) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text(source.title)
        Switch(checked = channel to source in selected, onCheckedChange = { app.select(channel, source, it) })
    }
}

internal suspend fun safely(action: suspend () -> String): String? = try {
    action()
} catch (e: CancellationException) {
    throw e
} catch (e: IllegalArgumentException) {
    e.message ?: "输入格式无效"
} catch (_: Exception) {
    "本机读取或保存失败，请重试"
}
