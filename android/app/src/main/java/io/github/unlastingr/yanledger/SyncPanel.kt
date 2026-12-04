package io.github.unlastingr.yanledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun SyncPanel(app: InkApplication) {
    val engine = app.repository.sync
    val preferences = app.syncPreferences
    val scope = rememberCoroutineScope()
    val pending by engine.pending.collectAsStateWithLifecycle(0)
    val conflicts by engine.conflicts.collectAsStateWithLifecycle(emptyList())
    val rejected by engine.rejected.collectAsStateWithLifecycle(emptyList())
    val snapshot by app.repository.snapshots.collectAsStateWithLifecycle(LedgerSnapshot())
    var address by remember { mutableStateOf(preferences.address()) }
    var configuring by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf<ConflictRow?>(null) }
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }

    fun perform(action: suspend () -> String) {
        if (busy) return
        busy = true
        scope.launch {
            try {
                status = safely { withContext(Dispatchers.IO) { action() } }.orEmpty()
                address = preferences.address()
            } finally {
                busy = false
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("自托管同步", style = MaterialTheme.typography.titleLarge)
        Text(address ?: "尚未配置，账本保存在本机。", Modifier.testTag("sync_address"))
        Text("同步由你手动发起，范围为账户和已确认账单（含备注）。识别草稿和原文留在本机。")
        OutlinedButton(enabled = !busy, onClick = { configuring = true }) {
            Text(if (address == null) "配置服务端" else "更改地址或令牌")
        }
        if (address != null) {
            Button(enabled = !busy, onClick = {
                perform {
                    val connection = requireNotNull(preferences.load()) { "请先配置同步服务端" }
                    val result = engine.synchronize(HttpLedgerRemote(connection))
                    val progress = "已发送 ${result.pushed} 条，拉取 ${result.pulled} 条变更，应用 ${result.removed} 条远端删除。"
                    progress + if (result.more) "还有待同步变更，可继续同步。" else ""
                }
            }) { Text(if (busy) "处理中" else "立即同步") }
            TextButton(enabled = !busy, onClick = {
                perform { preferences.clear(); "已清除同步配置。本机账本和原账本绑定已保留。" }
            }) { Text("暂停并清除凭据") }
        }
        if (status.isNotEmpty()) Text(status, Modifier.testTag("sync_status"))
        Text("待发送 ${pending} 条 · 冲突 ${conflicts.size} 条 · 被拒绝 ${rejected.size} 条")
        rejected.forEach { row ->
            Text("服务端未接受 ${describe(row.operation.record, snapshot.accounts)}。可修改对应账单后重试。")
        }
        conflicts.forEach { conflict ->
            val local = snapshot.rows.firstOrNull { it.id == conflict.id }?.record?.wire()
            OutlinedButton(enabled = !busy, onClick = { selection = conflict }) {
                Text("核对冲突 · ${describe(local, snapshot.accounts)}", maxLines = 2)
            }
        }
    }
    if (configuring) SyncConnectionDialog(address, dismiss = { configuring = false }) { connection ->
        configuring = false
        perform { preferences.save(connection); "已保存配置。点击「立即同步」才会连接服务端。" }
    }
    selection?.let { conflict ->
        AlertDialog(
            title = { Text("核对账本冲突") },
            onDismissRequest = { selection = null },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    val local = snapshot.rows.firstOrNull { it.id == conflict.id }?.record?.wire()
                    Text("本机 · ${describe(local, snapshot.accounts)}")
                    Text("服务端 · ${describe(conflict.remote, snapshot.accounts)}")
                    Text("保留本机后，需要再次同步才能提交。")
                }
            },
            confirmButton = { TextButton(onClick = {
                selection = null
                perform { engine.resolve(conflict, keepLocal = true); "已保留本机版本，等待同步。" }
            }) { Text("保留本机") } },
            dismissButton = {
                Row {
                    TextButton(onClick = { selection = null }) { Text("取消") }
                    TextButton(onClick = {
                        selection = null
                        perform { engine.resolve(conflict, keepLocal = false); "已采用服务端版本。" }
                    }) { Text("采用服务端") }
                }
            },
        )
    }
}

@Composable
private fun SyncConnectionDialog(address: String?, dismiss: () -> Unit, save: (SyncConnection) -> Unit) {
    var url by remember { mutableStateOf(address.orEmpty()) }
    var token by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }
    AlertDialog(
        title = { Text("配置自托管服务端") },
        onDismissRequest = dismiss,
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("请填写你信任的 HTTPS 服务和令牌。第一次同步会上传本机已有的账户和已确认账单。")
                OutlinedTextField(url, { url = it.take(2048) }, Modifier.fillMaxWidth().testTag("sync_endpoint"),
                    singleLine = true, label = { Text("HTTPS 服务地址") }, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
                OutlinedTextField(token, { token = it.take(128) }, Modifier.fillMaxWidth().testTag("sync_token"),
                    singleLine = true, label = { Text("账本令牌") }, visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            Button(enabled = url.isNotBlank() && token.isNotBlank(), onClick = {
                runCatching { SyncConnection.parse(url, token) }.onSuccess(save)
                    .onFailure { error = it.message ?: "配置无效" }
            }) { Text("保存同步配置") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}

private fun describe(record: WireRecord?, accounts: Map<String, Account>): String {
    if (record == null) return "没有对应记录"
    if (record.deleted) return "已删除账单"
    record.account?.let { return "账户 ${it.name} · ${it.currency}" }
    val entry = record.entry ?: return "账单"
    val currency = Currency.valueOf(entry.currency)
    val type = EntryType.fromWire(entry.type)
    val account = accounts[entry.accountId]?.name ?: entry.accountId
    val to = entry.toAccountId.takeIf(String::isNotEmpty)?.let { " → " + (accounts[it]?.name ?: it) }.orEmpty()
    val category = type.categories.firstOrNull { it.id == entry.category }?.label
    return listOfNotNull(entry.date, type.label, "${currency.format(entry.amountMinor)} ${entry.currency}",
        account + to, category, entry.note.takeIf(String::isNotBlank)).joinToString(" · ")
}
