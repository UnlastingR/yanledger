package io.github.unlastingr.yanledger

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

@Composable
internal fun RuleOriginDialog(
    source: Source,
    origin: RuleOrigin?,
    dismiss: () -> Unit,
    save: (String, String) -> Unit,
    disconnect: () -> Unit,
) {
    var url by remember { mutableStateOf(origin?.url.orEmpty()) }
    var key by remember { mutableStateOf(origin?.publicKey.orEmpty()) }
    val checked = remember(url, key) { runCatching { ruleOrigin(url, key) } }
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("${source.title} HTTPS 规则源") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("粘贴你信任的 RSA 公钥，并从独立渠道核对指纹。仅在点击检查更新时访问该地址。")
                OutlinedTextField(url, { url = it.take(MAX_RULE_URL_LENGTH) },
                    Modifier.fillMaxWidth().testTag("rule_origin_url"), singleLine = true,
                    label = { Text("HTTPS 文件地址") })
                OutlinedTextField(key, { key = it.take(MAX_RULE_KEY_LENGTH) },
                    Modifier.fillMaxWidth().testTag("rule_origin_key"), maxLines = 4,
                    label = { Text("公钥 PEM 或 Base64") })
                val validated = checked.getOrNull()
                if (validated != null) {
                    Text("SHA-256 指纹")
                    Text(validated.fingerprint, style = MaterialTheme.typography.bodySmall)
                } else if (url.isNotBlank() && key.isNotBlank()) {
                    Text(checked.exceptionOrNull()?.message ?: "规则源配置无效", color = MaterialTheme.colorScheme.error)
                }
                if (origin != null) TextButton(onClick = disconnect) { Text("移除规则源") }
            }
        },
        confirmButton = {
            Button(enabled = checked.isSuccess, onClick = { save(url, key) }) { Text("保存规则源") }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("取消") } },
    )
}
