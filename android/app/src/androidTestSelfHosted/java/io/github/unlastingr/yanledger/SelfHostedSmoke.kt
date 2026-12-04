package io.github.unlastingr.yanledger

import android.content.Intent
import android.os.Bundle
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.By
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.Until
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelfHostedSmoke {
    @get:Rule val compose = createEmptyComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var optIn: SmsOptIn
    private lateinit var activity: MainActivity

    @Before fun launch() {
        val context = instrumentation.targetContext
        optIn = SmsOptIn(context.inkApplication)
        activity = instrumentation.startActivitySync(Intent(context, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        }) as MainActivity
    }

    @Test fun optsInThroughAndroidPermissionUi() {
        assertNull(optIn.profile())
        assertFalse(optIn.granted())
        find("设置").performClick()
        scrollTo("选择银行")
        find("选择银行").performClick()
        find("工商银行").performClick()
        compose.onNodeWithTag("bank_sms_sender").performTextInput("5550100")
        val device = UiDevice.getInstance(instrumentation)
        hideKeyboard(device)
        scrollTo("授权并开启短信自动识别")
        find("授权并开启短信自动识别").performClick()
        val allow = device.wait(Until.findObject(By.res(java.util.regex.Pattern.compile(".*:id/permission_allow_button"))), 8_000)
        allow?.click()

        if (allow != null) {
            await("短信自动识别已开启 · 工商银行 · 5550100")
            assertEquals(SmsProfile("工商银行", "5550100"), optIn.profile())
        } else {
            await("系统未授权接收新短信。可通过短信分享入口继续记账。")
            assertNull(optIn.profile())
        }
        instrumentation.sendStatus(2, Bundle().apply {
            putString("smsAuthorization", if (optIn.granted()) "granted" else "unavailable")
        })
    }

    @Test fun onlyAllowedTransactionBecomesAnAutomaticDraft() {
        assertEquals(SmsProfile("工商银行", "5550100"), optIn.profile())
        find("待确认").performClick()
        await("银行交易短信 · 短信自动")
        find("1 笔待确认").assertIsDisplayed()
        find("18.20 CNY").assertIsDisplayed()
    }

    @Test fun keepsManualSharingWithAutomaticSmsDisabled() {
        find("设置").performClick()
        scrollTo("关闭短信自动识别")
        find("关闭短信自动识别").performClick()
        await("已关闭短信自动识别")
        assertNull(optIn.profile())
        find("待确认").performClick()
        val list = compose.onNodeWithTag("draft_list", useUnmergedTree = true)
        list.performScrollToNode(hasText("粘贴交易文字或银行短信"))
        compose.onNodeWithTag("recognition_input").performTextInput(
            "【工商银行】尾号0101 2026-12-04 08:31 支出CNY 19.20元。")
        hideKeyboard(UiDevice.getInstance(instrumentation))
        list.performScrollToNode(hasText("识别文字"))
        find("识别文字").performClick()
        list.performScrollToNode(hasText("银行交易短信 · 短信分享"))
        find("银行交易短信 · 短信分享").assertIsDisplayed()
    }

    private fun hideKeyboard(device: UiDevice) {
        val visible = compose.runOnUiThread {
            ViewCompat.getRootWindowInsets(activity.window.decorView)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        if (visible) device.pressBack()
    }

    private fun await(text: String) {
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText(text, useUnmergedTree = true)
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
        }
    }

    private fun scrollTo(text: String) =
        compose.onNodeWithTag("settings_list", useUnmergedTree = true).performScrollToNode(hasText(text))

    private fun find(text: String) = compose.onNodeWithText(text, useUnmergedTree = true)
}
