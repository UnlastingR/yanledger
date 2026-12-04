package io.github.unlastingr.yanledger

import android.content.Intent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LedgerSmoke {
    @get:Rule val compose = createEmptyComposeRule()
    private lateinit var activity: MainActivity

    @Before fun launchFromAndroid() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val launch = Intent(Intent.ACTION_MAIN).apply {
            setClass(instrumentation.targetContext, MainActivity::class.java)
            addCategory(Intent.CATEGORY_LAUNCHER)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }
        // The host script owns process shutdown between instrumentation invocations.
        activity = instrumentation.startActivitySync(launch) as MainActivity
    }

    @Test fun offlineCreateAndConfirm() {
        findText("记一笔").performClick()
        compose.onNodeWithTag("entry_amount").performTextInput("12.50")
        findText("分类 · 请选择").performScrollTo().performClick()
        findText("餐饮").performClick()
        compose.onNodeWithTag("entry_note").performScrollTo().performTextInput("手记验收")
        findText("保存账单").performClick()
        await("手记验收")
        evidenced("ledger-before-share")

        share(wechat("支付成功", "WX-SMOKE-20261204"))
        await("核对草稿")
        evidenced("recognition-draft")
        findText("核对草稿").performClick()
        await("餐饮", substring = true)
        evidenced("recognition-confirm")
        findText("确认入账").performClick()
        await("模拟茶室")
        evidenced("ledger-after-confirm")
    }

    @Test fun entriesPersistAfterForceStop() {
        await("手记验收")
        await("模拟茶室")
        findText("模拟茶室").assertIsDisplayed()
        evidenced("ledger-after-restart")
        findText("模拟茶室").performClick()
        compose.onNodeWithTag("entry_note").performScrollTo().performTextReplacement("模拟茶室·已编辑")
        findText("保存账单").performClick()
        await("模拟茶室·已编辑")
        findText("手记验收").performClick()
        findText("删除").performClick()
        findText("确认删除").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("手记验收", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun rulesUpdateAndRollbackWithoutRestart() {
        val initial = activity.inkApplication.rules.active(Source.WECHAT)
        val updated = initial.copy(version = 2, layouts = initial.layouts.map {
            if (it.id == "payment") it.copy(titles = listOf("模拟新版付款凭证")) else it
        })
        val input = wechat("模拟新版付款凭证", "WX-SMOKE-NEW-001")
        share(input)
        await("没有识别到可用交易", substring = true)
        openRuleSettings()
        install(ledgerJson.encodeToString(updated.copy(schemaVersion = 2)))
        await("此 APK 不支持该规则格式版本")
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("微信支付 · v1"))
        findText("微信支付 · v1").assertIsDisplayed()
        install(ledgerJson.encodeToString(updated))
        await("已启用 微信支付 v2")
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("微信支付 · v2"))
        evidenced("rule-update")
        share(input)
        await("核对草稿")
        findText("核对草稿").performClick()
        findText("丢弃").performClick()
        findText("确认丢弃").performClick()
        await("暂无待确认草稿")
        openRuleSettings()
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("切回 v1"))
        findText("切回 v1").performClick()
        await("已回退到 v1")
        share(wechat("模拟新版付款凭证", "WX-SMOKE-NEW-002"))
        await("没有识别到可用交易", substring = true)
    }

    private fun openRuleSettings() {
        findText("设置").performClick()
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("粘贴规则"))
    }

    private fun install(json: String) {
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("粘贴规则"))
        findText("粘贴规则").performClick()
        compose.onNodeWithTag("rule_input").performTextInput(json)
        findText("应用规则").performClick()
    }

    private fun share(text: String) {
        activity.runOnUiThread {
            activity.startActivity(Intent(Intent.ACTION_SEND).apply {
                setClass(activity, MainActivity::class.java)
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    private fun findText(value: String) = compose.onNodeWithText(value, useUnmergedTree = true)

    private fun await(text: String, substring: Boolean = false) {
        compose.waitUntil(12_000) {
            compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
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
