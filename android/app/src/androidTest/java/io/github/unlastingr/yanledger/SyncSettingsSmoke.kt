package io.github.unlastingr.yanledger

import android.content.Intent
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SyncSettingsSmoke {
    @get:Rule val compose = createEmptyComposeRule()

    @Test fun configIsOptInSealedAndCanBeClearedWithoutLosingLedger() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext.inkApplication
        val token = "c".repeat(64)
        instrumentation.startActivitySync(Intent(app, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        })
        assertNull(app.syncPreferences.address())
        node("设置").performClick()
        node("同步").performClick()
        node("尚未配置，账本保存在本机。").assertIsDisplayed()
        node("配置服务端").performClick()
        compose.onNodeWithTag("sync_endpoint").performTextInput("https://localhost:1")
        compose.onNodeWithTag("sync_token").performTextInput(token)
        node("保存同步配置").performSemanticsAction(SemanticsActions.OnClick)
        await("已保存配置。点击「立即同步」才会连接服务端。")
        assertEquals(token, app.syncPreferences.load()?.token)
        val saved = app.getSharedPreferences("ledger_sync", android.content.Context.MODE_PRIVATE).all
        assertFalse(saved.values.any { token in it.toString() })
        node("立即同步").performSemanticsAction(SemanticsActions.OnClick)
        await("连接服务端失败，请检查网络、HTTPS 证书和地址。本机账本已保留。")
        node("暂停并清除凭据").performSemanticsAction(SemanticsActions.OnClick)
        await("尚未配置，账本保存在本机。")
        assertNull(app.syncPreferences.load())
        node("账单").performClick()
        await("本月收支")
    }

    private fun node(text: String) = compose.onNodeWithText(text)

    private fun await(text: String) = compose.waitUntil(12_000) {
        compose.onAllNodesWithText(text, useUnmergedTree = true)
            .fetchSemanticsNodes(atLeastOneRootRequired = false).isNotEmpty()
    }
}
