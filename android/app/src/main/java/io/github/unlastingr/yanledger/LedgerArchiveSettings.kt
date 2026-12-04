package io.github.unlastingr.yanledger

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import java.time.LocalDate
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun LedgerArchiveSettings(repository: LedgerRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    fun transfer(action: suspend () -> String) {
        busy = true
        scope.launch {
            try {
                status = safely { withContext(Dispatchers.IO) { action() } }.orEmpty()
            } finally {
                busy = false
            }
        }
    }

    val export = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri?.scheme == "content") transfer {
            val bytes = repository.exportLedger()
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")) { "无法写入所选文件" }
                .use { it.write(bytes) }
            "已导出账户和账单"
        }
    }
    val import = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri?.scheme == "content") transfer {
            val archive = requireNotNull(context.contentResolver.openInputStream(uri)) { "无法读取所选文件" }
                .use(::readArchive)
            val result = repository.importLedger(archive)
            "已导入 ${result.added} 条记录，跳过 ${result.alreadyPresent} 条相同记录"
        }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("本地账本文件", style = MaterialTheme.typography.titleLarge)
        Text("导出文件含账户和已确认账单，为明文 JSON。请选可信的本机位置。待确认草稿、识别配置和去重记录会留在原安装。")
        OutlinedButton(enabled = !busy, onClick = { export.launch("YanLedger-${LocalDate.now()}.json") }) {
            Text("导出账本")
        }
        OutlinedButton(enabled = !busy, onClick = { import.launch(arrayOf("application/json", "text/plain")) }) {
            Text("导入账本")
        }
        if (status.isNotEmpty()) Text(status, Modifier.testTag("archive_status"))
    }
}
