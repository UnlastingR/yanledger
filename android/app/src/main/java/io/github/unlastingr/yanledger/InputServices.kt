package io.github.unlastingr.yanledger

import android.accessibilityservice.AccessibilityService
import android.app.Notification
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class PageService : AccessibilityService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val handler = Handler(Looper.getMainLooper())
    private val events = EventDebouncer()
    private var observation: Runnable? = null

    override fun onServiceConnected() {
        scope.launch {
            inkApplication.enabledSources.collect { selected ->
                val packages = selected.filter { it.first == Channel.PAGE && it.second != Source.TAOBAO }
                    .mapNotNull { it.second.packageName }
                serviceInfo = serviceInfo.apply {
                    // An empty system list means all packages. Use our own package while inactive.
                    packageNames = packages.ifEmpty { listOf(packageName) }.toTypedArray()
                }
            }
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        val source = Source.fromPackage(event.packageName?.toString().orEmpty()) ?: return
        if (source == Source.TAOBAO || Channel.PAGE to source !in inkApplication.enabledSources.value) return
        val window = event.windowId
        stopObservation()
        val scheduled = Runnable {
            if (Channel.PAGE to source !in inkApplication.enabledSources.value) return@Runnable
            val root = rootInActiveWindow ?: return@Runnable
            val text = readVisiblePage(root, source.packageName, window) ?: return@Runnable
            val key = "${source.key}:$window"
            if (events.accept(key, digest(text), SystemClock.elapsedRealtime())) {
                scope.launch(Dispatchers.Default) {
                    val candidate = inkApplication.recognition.recognize(text, Channel.PAGE, source) ?: return@launch
                    if (Channel.PAGE to source in inkApplication.enabledSources.value) {
                        inkApplication.repository.capture(candidate)
                    }
                }
            }
        }
        observation = scheduled
        handler.postDelayed(scheduled, 300)
    }

    override fun onInterrupt() = stopObservation()

    override fun onDestroy() {
        stopObservation()
        scope.cancel()
        super.onDestroy()
    }

    private fun stopObservation() {
        observation?.let(handler::removeCallbacks)
        observation = null
    }

    @Suppress("DEPRECATION")
    private fun readVisiblePage(root: AccessibilityNodeInfo, allowedPackage: String?, window: Int): String? {
        val pending = ArrayDeque<AccessibilityNodeInfo>()
        pending.add(root)
        val lines = mutableListOf<String>()
        var count = 1
        var chars = 0
        try {
            while (pending.isNotEmpty()) {
                val node = pending.removeLast()
                try {
                    if (node.packageName?.toString() != allowedPackage || node.windowId != window ||
                        !node.isVisibleToUser || node.isPassword) continue
                    val text = node.text ?: node.contentDescription
                    if (text != null && text.isNotBlank()) {
                        chars += text.length + 1
                        if (chars > MAX_TEXT_CHARS || lines.size >= 150) return null
                        lines.add(text.toString())
                    }
                    val children = node.childCount
                    if (children > 32 || count + children > 240) return null
                    for (index in children - 1 downTo 0) {
                        node.getChild(index)?.let { pending.add(it) }
                    }
                    count += children
                } finally {
                    node.recycle()
                }
            }
        } finally {
            pending.forEach { it.recycle() }
        }
        return lines.joinToString("\n")
    }
}

internal fun transactionNotificationText(notification: Notification): String? {
    if (notification.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
        notification.category == Notification.CATEGORY_MESSAGE) return null
    val extras = notification.extras ?: return null
    if (extras.containsKey(Notification.EXTRA_MESSAGES) ||
        extras.containsKey(Notification.EXTRA_HISTORIC_MESSAGES)) return null
    val title = extras.getCharSequence(Notification.EXTRA_TITLE) ?: ""
    val body = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
        ?: extras.getCharSequence(Notification.EXTRA_TEXT) ?: return null
    if (title.length + body.length + 1 > MAX_TEXT_CHARS) return null
    return "$title\n$body"
}

class TransactionNotificationService : NotificationListenerService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val events = EventDebouncer()

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val source = Source.fromPackage(sbn.packageName) ?: return
        if (source !in setOf(Source.WECHAT, Source.ALIPAY) ||
            Channel.NOTIFICATION to source !in inkApplication.enabledSources.value) return
        val text = sbn.notification?.let(::transactionNotificationText) ?: return
        if (!events.accept(source.key, digest(text), SystemClock.elapsedRealtime())) return
        scope.launch {
            val candidate = inkApplication.recognition.recognize(text, Channel.NOTIFICATION, source) ?: return@launch
            if (Channel.NOTIFICATION to source in inkApplication.enabledSources.value) {
                inkApplication.repository.capture(candidate)
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
