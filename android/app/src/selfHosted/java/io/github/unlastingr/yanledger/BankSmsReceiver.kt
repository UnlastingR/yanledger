package io.github.unlastingr.yanledger

import android.Manifest
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Telephony
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.Serializable

private val senderNumber = Regex("\\+?[0-9]{4,20}")
internal fun validSenderNumber(text: String): Boolean = senderNumber.matches(text)

@Serializable
internal data class SmsProfile(val bank: String, val sender: String)

internal class SmsOptIn(private val app: InkApplication) {
    private val prefs = app.getSharedPreferences("recognition_sources", Context.MODE_PRIVATE)
    private val component = ComponentName(app, BankSmsReceiver::class.java)

    fun supported(): Boolean =
        app.packageManager.hasSystemFeature(if (Build.VERSION.SDK_INT >= 33)
            PackageManager.FEATURE_TELEPHONY_MESSAGING else PackageManager.FEATURE_TELEPHONY)

    fun granted(): Boolean =
        ContextCompat.checkSelfPermission(app, Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    fun profile(): SmsProfile? = prefs.getString("sms_auto_profile", null)?.let { saved ->
        runCatching { ledgerJson.decodeFromString<SmsProfile>(saved) }.getOrNull()
    }

    fun banks(): List<BankHint> = app.rules.builtIn(Source.BANK_SMS).banks

    fun enable(profile: SmsProfile) {
        require(supported() && granted()) { "系统未授权接收新短信" }
        require(validSenderNumber(profile.sender) && banks().any { it.name == profile.bank }) {
            "请选择银行，填写短信详情中显示的发送号码"
        }
        require(prefs.edit().putString("sms_auto_profile", ledgerJson.encodeToString(profile)).commit()) {
            "保存短信设置失败"
        }
        componentEnabled(true)
    }

    fun disable() {
        componentEnabled(false)
        require(prefs.edit().remove("sms_auto_profile").commit()) { "清除短信设置失败" }
    }

    private fun componentEnabled(enabled: Boolean) {
        app.packageManager.setComponentEnabledSetting(component,
            if (enabled) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED,
            PackageManager.DONT_KILL_APP)
    }
}

class BankSmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return
        val app = context.inkApplication
        val optIn = SmsOptIn(app)
        val profile = optIn.profile() ?: return
        if (!optIn.granted()) return
        val parts = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }.getOrNull() ?: return
        if (parts.size !in 1..16 || parts.any { it?.originatingAddress != profile.sender }) return
        val pending = goAsync()
        CoroutineScope(Dispatchers.Default).launch {
            try {
                withTimeout(7_000) {
                    val pin = optIn.banks().firstOrNull { it.name == profile.bank } ?: return@withTimeout
                    val text = StringBuilder()
                    for (part in parts) {
                        val body = part?.messageBody ?: return@withTimeout
                        if (text.length + body.length > 2048) return@withTimeout
                        text.append(body)
                    }
                    val candidate = app.recognition.receivedSms(text.toString(), pin) ?: return@withTimeout
                    if (optIn.granted() && optIn.profile() == profile) app.repository.capture(candidate)
                }
            } catch (_: Exception) {
                // SMS content and parsing exceptions must not reach app logs.
            } finally {
                pending.finish()
            }
        }
    }
}
