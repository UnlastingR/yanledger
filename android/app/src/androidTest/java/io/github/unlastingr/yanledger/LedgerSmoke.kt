package io.github.unlastingr.yanledger

import android.content.ContentValues
import android.content.Intent
import android.os.Environment
import android.os.ParcelFileDescriptor
import android.provider.MediaStore
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
import java.time.LocalDate
import org.junit.Assert.assertEquals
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
        openQuickEntry()
        enterAmount("12.50")
        selectCategory("food")
        evidenced("02-quick-entry")
        writeNote("手记验收")
        compose.onNodeWithTag("amount_date").performClick()
        compose.onNodeWithTag("entry_date").performTextReplacement(LocalDate.now().minusDays(1).toString())
        compose.onNodeWithText("应用日期").performClick()
        compose.onNodeWithTag("entry_save").performClick()
        await("手记验收")

        openQuickEntry()
        compose.onNodeWithTag("entry_type_income").performClick()
        enterAmount("56")
        selectCategory("salary")
        compose.onNodeWithTag("entry_save").performClick()
        await("+56.00")

        openQuickEntry()
        compose.onNodeWithTag("entry_type_transfer").performClick()
        enterAmount("8")
        findText("转入账户 · 请选择").performClick()
        findText("银行卡").performClick()
        compose.onNodeWithTag("entry_save").performClick()
        await("现金 → 银行卡")

        share(wechat("支付成功", "WX-SMOKE-20261204"))
        await("核对草稿")
        findText("核对草稿").performClick()
        await("餐饮", substring = true)
        compose.onNodeWithTag("amount_clear").performClick()
        enterAmount("18.30")
        compose.onNodeWithTag("entry_save").performClick()
        await("模拟茶室")
        await("−18.30")
        evidenced("01-ledger")

        share(wechat("支付成功", null))
        await("疑似重复，请核对已有草稿和账单")
        findText("核对草稿").performClick()
        await("疑似重复，请核对同类交易")
        evidenced("03-recognition-review")
        compose.onNodeWithTag("entry_categories", useUnmergedTree = true)
            .performScrollToNode(hasText("按商户名称建议"))
        findText("按商户名称建议").assertIsDisplayed()
        findText("丢弃").performClick()
        findText("确认丢弃").performClick()
        await("暂无待确认草稿")
    }

    @Test fun recordsConsecutivelyWithoutLeavingTheEditor() {
        openQuickEntry()
        selectCategory("transport")
        enterAmount("4.20")
        writeNote("连续录入首笔")
        compose.onNodeWithTag("entry_again").assertIsDisplayed().performClick()
        await("添加备注")
        compose.onNodeWithTag("entry_amount_value", useUnmergedTree = true).assertTextEquals("0")
        compose.onNodeWithTag("entry_category_transport").assertIsSelected()
        enterAmount("2.10")
        compose.onNodeWithTag("entry_save").assertIsDisplayed().performClick()
        await("本月收支")
        scrollLedgerTo("连续录入首笔")
        findText("连续录入首笔").assertIsDisplayed()
        scrollLedgerTo("−2.10")
        findText("−2.10").assertIsDisplayed()
    }

    @Test fun capturesTheSameWorkflowAt412dp() {
        assertEquals(412, activity.resources.configuration.screenWidthDp)
        offlineCreateAndConfirm()
    }

    @Test fun retainsConfirmedEntryAndPendingDraftAfterUpgrade() {
        scrollLedgerTo("手记验收")
        findText("手记验收").assertIsDisplayed()
        findText("−12.50").assertIsDisplayed()
        findText("待确认").performClick()
        await("1 笔待确认")
        findText("升级前草稿").assertIsDisplayed()
        findText("23.50 CNY").assertIsDisplayed()
    }

    @Test fun restoresLegacyDebugExportThroughPicker() =
        restoreLegacyFile("yanledger-legacy-ci.json", 4, "手记验收", "−12.50", "legacy-import-verified")

    @Test fun restoresPublishedFirstPreviewThroughPicker() =
        restoreLegacyFile("yanledger-0.1.0-ci.json", 1, "首版模拟茶室", "−7.50", "legacy-010-import-verified")

    private fun restoreLegacyFile(name: String, count: Int, note: String, amount: String, screenshot: String) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val resolver = instrumentation.targetContext.contentResolver
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "application/json")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val download = requireNotNull(resolver.insert(
            MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY), values,
        ))
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/$name"),
        ).use { fixture ->
            requireNotNull(resolver.openOutputStream(download)).use { fixture.copyTo(it) }
        }
        resolver.update(download, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)

        findText("设置").performClick()
        findText("账本文件").performClick()
        findText("导入账本").performClick()
        val device = UiDevice.getInstance(instrumentation)
        val file = device.findObject(UiSelector().text(name))
        if (!file.waitForExists(2_000)) {
            val roots = device.findObject(UiSelector().description("Show roots"))
            if (roots.exists()) roots.click()
            device.waitForIdle(3_000)
            val downloads = device.findObject(UiSelector().text("Downloads").resourceIdMatches(".*:id/title"))
            check(downloads.waitForExists(8_000)) { "Android document picker did not show Downloads" }
            downloads.click()
        }
        if (!file.waitForExists(8_000)) {
            evidenced("legacy-picker")
            error("Android document picker did not show the published synthetic backup")
        }
        // The picker can close before UiObject acknowledges its click.
        file.click()
        await("已导入 $count 条记录，跳过 0 条相同记录")
        evidenced(screenshot)
        findText("账单").performClick()
        scrollLedgerTo(note)
        findText(note).assertIsDisplayed()
        findText(amount).assertIsDisplayed()
    }

    @Test fun entriesPersistAfterForceStop() {
        scrollLedgerTo("手记验收")
        await("手记验收")
        scrollLedgerTo("模拟茶室")
        await("模拟茶室")
        findText("模拟茶室").assertIsDisplayed()
        evidenced("ledger-after-restart")
        findText("模拟茶室").performClick()
        writeNote("模拟茶室·已编辑")
        compose.onNodeWithTag("entry_save").performClick()
        await("模拟茶室·已编辑")
        scrollLedgerTo("手记验收")
        findText("手记验收").performClick()
        findText("删除").performClick()
        findText("确认删除").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodesWithText("手记验收", useUnmergedTree = true).fetchSemanticsNodes().isEmpty()
        }
    }

    @Test fun settledOrderDetailsThroughAndroidShare() {
        checkSettledOrder(
            """
            拼多多
            先用后付账单详情
            交易状态：已扣款
            订单金额：¥32.00
            优惠金额：¥7.50
            实际扣款：¥24.50
            交易方向：扣款
            扣款时间：2026-12-04 08:30:12
            交易单号：PDD-SMOKE-ORDER-01
            """.trimIndent(),
            "24.50 CNY", "付款",
        )
        checkSettledOrder(
            """
            京东
            京东钱包部分退款详情
            状态：部分退款已到账
            原支付金额：¥100.00
            本次退款金额：¥15.20
            交易方向：退款入账
            交易时间：2026-12-04 08:22
            退款单号：JD-SMOKE-REFUND-01
            """.trimIndent(),
            "15.20 CNY", "退款",
        )
        val voucher = """
            美团
            代金券订单详情
            状态：已支付
            实付金额：¥11.00
            交易方向：支出
        """.trimIndent()
        share(voucher)
        await("没有识别到可用交易", substring = true)
        checkSettledOrder(voucher + "\n付款时间：2026-12-04 15:00", "11.00 CNY", "付款")
    }

    private fun checkSettledOrder(text: String, amount: String, scenario: String) {
        share(text)
        await(amount)
        await(scenario, substring = true)
        findText("核对草稿").performClick()
        findText("丢弃").performClick()
        findText("确认丢弃").performClick()
        await("暂无待确认草稿")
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
        findText("规则设置").performClick()
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("粘贴规则"))
    }

    private fun install(json: String) {
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText("粘贴规则"))
        findText("粘贴规则").performClick()
        compose.onNodeWithTag("rule_input").performTextInput(json)
        findText("应用规则").performClick()
    }

    private fun share(text: String) {
        compose.runOnUiThread {
            activity.startActivity(Intent(Intent.ACTION_SEND).apply {
                setClass(activity, MainActivity::class.java)
                type = "text/plain"
                putExtra(Intent.EXTRA_TEXT, text)
                addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP)
            })
        }
    }

    private fun openQuickEntry() {
        compose.waitUntil(8_000) {
            compose.runOnUiThread {
                ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) != true
            }
        }
        compose.onNodeWithTag("open_entry").performClick()
        compose.waitUntil(8_000) {
            compose.onAllNodesWithTag("amount_keypad").fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun writeNote(text: String) {
        compose.onNodeWithTag("amount_note").performClick()
        compose.onNodeWithTag("entry_note").performTextReplacement(text)
        compose.onNodeWithText("应用备注").performClick()
    }

    private fun enterAmount(value: String) {
        val amountTag = "amount_key_"
        value.forEach { key -> compose.onNodeWithTag(amountTag + key).performClick() }
        compose.onNodeWithTag("entry_amount_value", useUnmergedTree = true).assertTextEquals(value)
    }

    private fun selectCategory(category: String) {
        compose.onNodeWithTag("entry_category_" + category).performScrollTo().performClick()
    }

    private fun scrollLedgerTo(text: String) {
        // The first frame after installation or a force-stop can precede Room's first emission.
        compose.waitUntil(12_000) {
            compose.onAllNodesWithTag("ledger_day", useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
        try {
            compose.onNodeWithTag("ledger_list", useUnmergedTree = true).performScrollToNode(hasText(text))
        } catch (failure: AssertionError) {
            evidenced("ledger-scroll-failure")
            throw failure
        }
    }

    private fun findText(value: String) = compose.onNodeWithText(value, useUnmergedTree = true)

    private fun await(text: String, substring: Boolean = false) {
        compose.waitUntil(12_000) {
            compose.onAllNodesWithText(text, substring = substring, useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun evidenced(label: String) {
        compose.mainClock.advanceTimeBy(350)
        compose.waitForIdle()
        // The hosted test app contains only scripted, fictional purchases.
        val device = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation()
        val folder = "/sdcard/Download/yanledger-evidence"
        val layoutSample = label in setOf("01-ledger", "02-quick-entry", "03-recognition-review")
        val width = activity.resources.configuration.screenWidthDp
        if (layoutSample) check(width == 320 || width == 412) { "Unexpected preview width $width dp" }
        val filename = if (layoutSample && width == 412) "412dp-$label" else label
        listOf("mkdir -p $folder", "screencap -p $folder/$filename.png").forEach { command ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(device.uiAutomation.executeShellCommand(command))
                .use { it.readBytes() }
        }
    }

    private fun wechat(title: String, reference: String?) = """
        微信支付
        $title
        状态：支付成功
        支付金额：￥18.20
        交易方向：支出
        交易时间：${LocalDate.now()} 09:30:12
        ${reference?.let { "交易单号：$it" }.orEmpty()}
        商户：模拟茶室
    """.trimIndent()
}
