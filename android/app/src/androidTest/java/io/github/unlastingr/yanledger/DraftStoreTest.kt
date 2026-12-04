package io.github.unlastingr.yanledger

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DraftStoreTest {
    @Test fun confirmationAtomicAndSameAmountNotDropped() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val database = Room.inMemoryDatabaseBuilder(context, LedgerDatabase::class.java).build()
        try {
            val repo = LedgerRepository(database)
            val first = Candidate("wechat", "page", "payment", 1, 1820, "expense",
                "2026-12-04T09:30", "模拟茶室", "wechat:example-1")
            assertTrue(repo.capture(first))
            assertFalse(repo.capture(first.copy(channel = "notification")))
            assertTrue(repo.capture(first.copy(stableKey = "wechat:example-2")))
            assertTrue(repo.capture(first.copy(source = "bank_sms", channel = "sms", merchant = "虚构银行",
                stableKey = null)))
            val snapshot = repo.snapshots.first()
            assertEquals(3, snapshot.drafts.size)
            assertFalse(snapshot.drafts.first { it.stableKey == "wechat:example-2" }.possibleDuplicate)
            assertTrue(snapshot.drafts.first { it.stableKey == null }.possibleDuplicate)
            assertTrue(snapshot.entries.isEmpty())
            val draft = snapshot.drafts.first { it.stableKey == "wechat:example-1" }
            repo.saveEntry(null, Entry("expense", 1820, "CNY", CASH_ID,
                category = "food", date = "2026-12-04", note = "模拟茶室"), draft)
            val saved = repo.snapshots.first()
            assertEquals(2, saved.drafts.size)
            assertEquals(1820L, saved.entries.single().second.amountMinor)
            assertFalse(repo.capture(first))
        } finally {
            database.close()
        }
    }
}
