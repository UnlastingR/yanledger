package io.github.unlastingr.yanledger

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.lifecycle.compose.LifecycleResumeEffect

@Composable
internal fun SmsSettings(app: InkApplication) {
    val context = LocalContext.current
    val focus = LocalFocusManager.current
    val keyboard = LocalSoftwareKeyboardController.current
    val optIn = remember(app) { SmsOptIn(app) }
    var profile by remember { mutableStateOf(optIn.profile()) }
    var granted by remember { mutableStateOf(optIn.granted()) }
    var bank by rememberSaveable { mutableStateOf(profile?.bank.orEmpty()) }
    var sender by rememberSaveable { mutableStateOf(profile?.sender.orEmpty()) }
    var message by rememberSaveable { mutableStateOf("") }
    var choices by remember { mutableStateOf(false) }

    fun enable() {
        message = runCatching {
            optIn.enable(SmsProfile(bank, sender.trim()))
            profile = optIn.profile()
            "已开启，匹配的交易会进入待确认"
        }.getOrElse { it.message ?: "保存短信设置失败" }
    }

    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed ->
        granted = allowed
        if (allowed) enable() else message = "系统未授权接收新短信。可通过短信分享入口继续记账。"
    }
    LifecycleResumeEffect(optIn) {
        granted = optIn.granted()
        onPauseOrDispose { }
    }

    HorizontalDivider()
    Text("银行短信", style = MaterialTheme.typography.titleLarge)
    Text("可在「待确认」粘贴或主动分享。自动识别默认关闭。Android 的授权覆盖新短信，砚账只检查你指定的银行号码，不读取历史，不保留或上传原文。")
    if (!optIn.supported()) {
        Text("此设备未提供短信接收能力。可用分享或粘贴。")
    } else if (profile != null) {
        Text(if (granted) "短信自动识别已开启 · ${profile?.bank} · ${profile?.sender}"
            else "系统短信权限已撤回，自动识别已暂停。")
        OutlinedButton(onClick = {
            message = runCatching {
                optIn.disable()
                profile = null
                "已关闭短信自动识别"
            }.getOrElse { "关闭短信识别失败，请在系统中撤回短信权限" }
        }) { Text("关闭短信自动识别") }
        if (!granted) {
            OutlinedButton(onClick = { permission.launch(Manifest.permission.RECEIVE_SMS) }) {
                Text("重新请求短信授权")
            }
        }
    } else {
        Box {
            OutlinedButton(onClick = { choices = true }) { Text(bank.ifEmpty { "选择银行" }) }
            DropdownMenu(expanded = choices, onDismissRequest = { choices = false }) {
                optIn.banks().forEach { option ->
                    DropdownMenuItem(text = { Text(option.name) }, onClick = { bank = option.name; choices = false })
                }
            }
        }
        OutlinedTextField(sender, { sender = it.take(21) }, Modifier.fillMaxWidth().testTag("bank_sms_sender"),
            singleLine = true, label = { Text("银行短信发送号码") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone))
        Button(
            modifier = Modifier.testTag("bank_sms_enable"),
            enabled = bank.isNotEmpty() && validSenderNumber(sender.trim()),
            onClick = {
                focus.clearFocus(force = true)
                keyboard?.hide()
                if (granted) enable() else {
                    message = "正在请求 Android 短信授权"
                    permission.launch(Manifest.permission.RECEIVE_SMS)
                }
            },
        ) { Text("授权并开启短信自动识别") }
        if (!granted && message.isNotEmpty()) {
            OutlinedButton(onClick = {
                context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:${app.packageName}")))
            }) { Text("查看系统短信权限") }
        }
    }
    if (message.isNotEmpty()) Text(message, Modifier.testTag("bank_sms_status"))
}
