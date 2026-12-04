package io.github.unlastingr.yanledger

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Application
import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.core.app.NotificationManagerCompat
import androidx.room.Room
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class InkApplication : Application() {
    private val rulePrefs by lazy { getSharedPreferences("recognition_rules", MODE_PRIVATE) }
    private val originPrefs by lazy { getSharedPreferences("recognition_rule_origins", MODE_PRIVATE) }
    private val accessPrefs by lazy { getSharedPreferences("recognition_sources", MODE_PRIVATE) }

    internal val rules by lazy {
        Rules(Source.entries.associateWith { source ->
            assets.open("recognition/${source.key}.json").use { input -> parseRule(readRule(input)) }
        }, object : RuleStorage {
            override fun read(source: Source): String? = rulePrefs.getString(source.key, null)
            override fun write(source: Source, value: String): Boolean =
                rulePrefs.edit().putString(source.key, value).commit()
        })
    }

    internal val ruleUpdates by lazy {
        RuleUpdates(rules, object : RuleOriginStorage {
            override fun read(source: Source): String? = originPrefs.getString(source.key, null)
            override fun write(source: Source, value: String?): Boolean =
                originPrefs.edit().putString(source.key, value).commit()
        })
    }

    internal val syncPreferences by lazy { SyncPreferences(this) }

    internal val repository by lazy {
        LedgerRepository(Room.databaseBuilder(this, LedgerDatabase::class.java, "yanledger.db")
            .addMigrations(syncMigration).build())
    }
    internal val recognition by lazy { Recognition(rules::active) }
    private val selection by lazy {
        MutableStateFlow(setOf(Channel.PAGE, Channel.NOTIFICATION).flatMap { channel ->
            Source.entries.filter { accessPrefs.getBoolean(selectionKey(channel, it), false) }
                .map { channel to it }
        }.toSet())
    }
    internal val enabledSources: StateFlow<Set<Pair<Channel, Source>>> get() = selection

    internal fun select(channel: Channel, source: Source, enabled: Boolean) {
        val key = channel to source
        accessPrefs.edit().putBoolean(selectionKey(channel, source), enabled).apply()
        selection.value = if (enabled) selection.value + key else selection.value - key
    }

    private fun selectionKey(channel: Channel, source: Source) = "${channel.key}.${source.key}"

    internal fun pageAccessGranted(): Boolean =
        getSystemService(AccessibilityManager::class.java)
            .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK).any {
                it.resolveInfo?.serviceInfo?.name == PageService::class.java.name &&
                    it.resolveInfo?.serviceInfo?.packageName == packageName
            }

    internal fun notificationAccessGranted(): Boolean =
        packageName in NotificationManagerCompat.getEnabledListenerPackages(this)
}

internal val Context.inkApplication: InkApplication get() = applicationContext as InkApplication
