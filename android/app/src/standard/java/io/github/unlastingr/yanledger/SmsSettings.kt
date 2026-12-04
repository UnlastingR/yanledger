package io.github.unlastingr.yanledger

import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable

@Composable
internal fun SmsSettings(app: InkApplication) {
    HorizontalDivider()
    Text("银行短信", style = MaterialTheme.typography.titleLarge)
    Text("在「待确认」页粘贴交易短信，或从短信应用主动分享。")
}
