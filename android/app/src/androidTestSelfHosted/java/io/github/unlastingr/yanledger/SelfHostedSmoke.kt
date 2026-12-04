package io.github.unlastingr.yanledger

import android.content.Intent
import android.os.Bundle
import android.os.ParcelFileDescriptor
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.uiautomator.UiDevice
import androidx.test.uiautomator.UiSelector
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
        if (!optIn.supported()) {
            scrollTo("此设备未提供短信接收能力。可用分享或粘贴。")
            find("此设备未提供短信接收能力。可用分享或粘贴。").assertIsDisplayed()
            smsStatus("smsAuthorization", "unavailable")
            return
        }
        scrollTo("选择银行")
        find("选择银行").performClick()
        find("工商银行").performClick()
        compose.onNodeWithTag("bank_sms_sender").performTextInput("5550100")
        val device = UiDevice.getInstance(instrumentation)
        hideKeyboard(device)
        scrollTo("授权并开启短信自动识别")
        compose.onNodeWithTag("bank_sms_enable").assertIsEnabled()
            .performSemanticsAction(SemanticsActions.OnClick)
        val allow = device.findObject(UiSelector().resourceIdMatches(".*:id/permission_allow_button"))
        val allowText = device.findObject(UiSelector().text("Allow").clickable(true))
        if (allow.waitForExists(5_000)) allow.click() else if (allowText.exists()) allowText.click()

        val denied = "系统未授权接收新短信。可通过短信分享入口继续记账。"
        try {
            // Android can finish the permission dialog before the click reports an acknowledgement.
            compose.waitUntil(12_000) {
                optIn.profile() != null || compose.onAllNodesWithText(denied, useUnmergedTree = true)
                    .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
            }
            if (optIn.granted()) {
                assertEquals(SmsProfile("工商银行", "5550100"), optIn.profile())
                await("短信自动识别已开启 · 工商银行 · 5550100")
            } else {
                scrollTo(denied)
                find(denied).assertIsDisplayed()
                assertNull(optIn.profile())
            }
        } catch (failure: Throwable) {
            capture("sms-runtime-permission")
            throw failure
        }
        smsStatus("smsAuthorization", if (optIn.granted()) "granted" else "unavailable")
    }

    @Test fun onlyAllowedTransactionBecomesAnAutomaticDraft() {
        assertEquals(SmsProfile("工商银行", "5550100"), optIn.profile())
        find("待确认").performClick()
        smsStatus("smsDelivery", "ready")
        await("银行交易短信 · 短信自动")
        find("1 笔待确认").assertIsDisplayed()
        find("18.20 CNY").assertIsDisplayed()
        capture("sms-automatic-verified")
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
        list.performScrollToIndex(0)
        await("银行交易短信 · 短信分享")
        find("银行交易短信 · 短信分享").assertIsDisplayed()
    }

    private fun smsStatus(key: String, value: String) =
        instrumentation.sendStatus(2, Bundle().apply { putString(key, value) })

    private fun capture(name: String) {
        val folder = "/sdcard/Download/yanledger-evidence"
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("mkdir -p $folder"),
        ).use { it.readBytes() }
        ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("screencap -p $folder/$name.png"),
        ).use { it.readBytes() }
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
