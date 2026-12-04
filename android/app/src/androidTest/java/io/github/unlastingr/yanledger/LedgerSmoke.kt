package io.github.unlastingr.yanledger

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerSmoke {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun offlineCreateAndConfirm() {
        compose.onNodeWithText("记一笔").performClick()
        compose.onNodeWithTag("entry_amount").performTextInput("12.50")
        compose.onNodeWithText("分类 · 请选择").performScrollTo().performClick()
        compose.onNodeWithText("餐饮").performClick()
        compose.onNodeWithTag("entry_note").performScrollTo().performTextInput("手记验收")
        compose.onNodeWithText("保存账单").performClick()
        await("手记验收")
        evidenced("ledger-before-share")

        share(wechat("支付成功", "WX-SMOKE-20261204"))
        await("核对草稿")
        evidenced("recognition-draft")
        compose.onNodeWithText("核对草稿").performClick()
        await("餐饮", substring = true)
        evidenced("recognition-confirm")
        compose.onNodeWithText("确认入账").performClick()
        await("模拟茶室")
    }

    @Test fun entriesPersistAfterForceStop() {
        await("手记验收")
        await("模拟茶室")
        compose.onNodeWithText("模拟茶室").assertIsDisplayed()
        evidenced("ledger-after-restart")
        compose.onNodeWithText("模拟茶室").performClick()
        compose.onNodeWithTag("entry_note").performScrollTo().performTextReplacement("模拟茶室·已编辑")
        compose.onNodeWithText("保存账单").performClick()
        await("模拟茶室·已编辑")
        compose.onNodeWithText("手记验收").performClick()
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("确认删除").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("手记验收").fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun rulesUpdateAndRollbackWithoutRestart() {
        val initial = compose.activity.inkApplication.rules.active(Source.WECHAT)
        val updated = initial.copy(version = 2, layouts = initial.layouts.map {
            if (it.id == "payment") it.copy(titles = listOf("模拟新版付款凭证")) else it
        })
        val input = wechat("模拟新版付款凭证", "WX-SMOKE-NEW-001")
        share(input)
        await("没有识别到可用交易", substring = true)
        openRuleSettings()
        install(ledgerJson.encodeToString(updated.copy(schemaVersion = 2)))
        await("此 APK 不支持该规则格式版本")
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText("微信支付 · v1"))
        compose.onNodeWithText("微信支付 · v1").assertIsDisplayed()
        install(ledgerJson.encodeToString(updated))
        await("已启用 微信支付 v2")
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText("微信支付 · v2"))
        evidenced("rule-update")
        share(input)
        await("核对草稿")
        compose.onNodeWithText("核对草稿").performClick()
        compose.onNodeWithText("丢弃").performClick()
        compose.onNodeWithText("确认丢弃").performClick()
        await("暂无待确认草稿")
        openRuleSettings()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText("切回 v1"))
        compose.onNodeWithText("切回 v1").performClick()
        await("已回退到 v1")
        share(wechat("模拟新版付款凭证", "WX-SMOKE-NEW-002"))
        await("没有识别到可用交易", substring = true)
    }

    private fun openRuleSettings() {
        compose.onNodeWithText("设置").performClick()
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText("粘贴规则"))
    }

    private fun install(json: String) {
        compose.onNodeWithTag("settings_list").performScrollToNode(hasText("粘贴规则"))
        compose.onNodeWithText("粘贴规则").performClick()
        compose.onNodeWithTag("rule_input").performTextInput(json)
        compose.onNodeWithText("应用规则").performClick()
    }

    private fun share(text: String) {
        compose.activity.runOnUiThread {
            compose.activity.startActivity(Intent(Intent.ACTION_SEND).apply {
                setClass(compose.activity, MainActivity::class.java)
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    private fun await(text: String, substring: Boolean = false) {
        compose.waitUntil(12_000) {
            compose.onAllNodesWithText(text, substring = substring).fetchSemanticsNodes().isNotEmpty()
        }
    }

    private fun evidenced(label: String) {
        // The hosted test app contains only scripted, fictional purchases.
        val device = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val folder = "/sdcard/Download/yanledger-evidence"
        listOf("mkdir -p $folder", "screencap -p $folder/$label.png").forEach { command ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(device.uiAutomation.executeShellCommand(command))
                .use { it.readBytes() }
        }
    }

    private fun wechat(title: String, reference: String) = """
        微信支付
        $title
        状态：支付成功
        支付金额：￥18.20
        交易方向：支出
        交易时间：2026-12-04 09:30:12
        交易单号：$reference
        商户：模拟茶室
    """.trimIndent()
}
