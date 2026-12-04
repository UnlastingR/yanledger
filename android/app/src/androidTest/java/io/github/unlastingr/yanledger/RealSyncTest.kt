package io.github.unlastingr.yanledger

import android.os.ParcelFileDescriptor
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.decodeCertificatePem
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RealSyncTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val app = instrumentation.targetContext.inkApplication

    @Test fun twoClientsRecoverFromLostReplyAndResolveAgainstRealPostgres() = runBlocking {
        val fixtureCA = ParcelFileDescriptor.AutoCloseInputStream(
            instrumentation.uiAutomation.executeShellCommand("cat /data/local/tmp/yanledger-test-ca.pem"),
        ).use { it.readBytes().decodeToString().decodeCertificatePem() }
        val certificates = HandshakeCertificates.Builder().addTrustedCertificate(fixtureCA).build()
        val transport = OkHttpClient.Builder()
            .sslSocketFactory(certificates.sslSocketFactory(), certificates.trustManager).build()
        val primary = SyncConnection.parse("https://localhost:8787", "a".repeat(64))
        val other = SyncConnection.parse("https://localhost:8787", "b".repeat(64))
        val remote = HttpLedgerRemote(primary, transport)
        val isolated = HttpLedgerRemote(other, transport)

        val name = "sync-ci-${newId()}.db"
        fun openA() = Room.databaseBuilder(app, LedgerDatabase::class.java, name).build()
        var dbA = openA()
        val dbB = Room.inMemoryDatabaseBuilder(app, LedgerDatabase::class.java).build()
        val dbC = Room.inMemoryDatabaseBuilder(app, LedgerDatabase::class.java).build()
        try {
            var a = LedgerRepository(dbA)
            val b = LedgerRepository(dbB)
            val c = LedgerRepository(dbC)
            a.createAccount("模拟钱包", Currency.CNY)
            val account = a.snapshots.first().accounts.entries.single { it.value.name == "模拟钱包" }
            val expense = Entry("expense", 1250L, "CNY", account.key,
                category = "food", date = "2026-12-04", note = "待同步的合成账单")
            a.saveEntry(null, expense)
            a.saveEntry(null, Entry("transfer", 250L, "CNY", CASH_ID, account.key,
                date = "2026-12-04", note = "合成转账"))
            a.capture(Candidate("wechat", "text", "payment", 1, 100L, "expense",
                "2026-12-04T12:00:00", "独立草稿只留本机", "fake-draft-reference"))

            val disconnected = HttpLedgerRemote(SyncConnection.parse("https://localhost:1", "a".repeat(64)), transport)
            expectFailure("network") { a.sync.synchronize(disconnected) }
            assertEquals(2, a.snapshots.first().entries.size)
            assertEquals(3, a.sync.pending.first())
            a.sync.synchronize(remote)
            b.sync.synchronize(remote)
            assertEquals(account.value, b.snapshots.first().accounts[account.key])
            assertEquals(2, b.snapshots.first().entries.size)
            assertEquals(250L, b.snapshots.first().entries.single { it.second.type == "transfer" }.second.accountImpact(account.key))
            assertEquals(1, a.snapshots.first().drafts.size)
            assertTrue(b.snapshots.first().drafts.isEmpty())
            assertEquals(3, remote.pull(null, 0, 100).changes.size)

            c.sync.synchronize(isolated)
            assertTrue(c.snapshots.first().entries.isEmpty())
            val cursorA = requireNotNull(dbA.syncDao().cursor())
            val cursorC = requireNotNull(dbC.syncDao().cursor())
            assertTrue(cursorA.ledgerId != cursorC.ledgerId)

            a.saveEntry(null, expense.copy(amountMinor = 770L, note = "断线后新增"))
            val pendingRecord = entry(a, "断线后新增").first
            val drop = AtomicBoolean(true)
            val flakyTransport = transport.newBuilder().addInterceptor { chain ->
                val request = chain.request()
                val response = chain.proceed(request)
                if (request.method == "POST" && drop.compareAndSet(true, false)) {
                    val sent = Buffer().also { request.body?.writeTo(it) }.readUtf8()
                    assertFalse(sent.contains("独立草稿只留本机"))
                    assertFalse(sent.contains("fake-draft-reference"))
                    assertFalse(sent.contains("\"origin\""))
                    response.close()
                    throw IOException("synthetic loss after server reply")
                }
                response
            }.build()
            expectFailure("network") { a.sync.synchronize(HttpLedgerRemote(primary, flakyTransport)) }
            val replay = requireNotNull(dbA.syncDao().pending(pendingRecord.id))
            assertTrue(replay.attempted)
            assertEquals(1, remote.pull(null, 0, 100).changes.count { it.record.id == pendingRecord.id })

            // The transmitted request remains immutable across a local edit and process-like reopen.
            a.saveEntry(pendingRecord, expense.copy(amountMinor = 880L, note = "断线后新增"))
            assertEquals(replay, dbA.syncDao().pending(pendingRecord.id))
            dbA.close()
            dbA = openA()
            a = LedgerRepository(dbA)
            assertEquals(replay, dbA.syncDao().pending(pendingRecord.id))
            expectFailure("ledger_mismatch") { a.sync.synchronize(isolated) }
            assertEquals(replay, dbA.syncDao().pending(pendingRecord.id))
            assertTrue(isolated.pull(null, 0, 100).changes.isEmpty())
            a.sync.synchronize(remote)
            b.sync.synchronize(remote)
            b.sync.synchronize(remote)
            assertNull(dbA.syncDao().pending(pendingRecord.id))
            assertEquals(880L, entry(b, "断线后新增").second.amountMinor)
            assertEquals(3, b.snapshots.first().entries.size)
            assertEquals(2, remote.pull(null, 0, 100).changes.count { it.record.id == pendingRecord.id })

            val first = entry(a, expense.note).first
            val peer = entry(b, expense.note).first
            a.saveEntry(first, expense.copy(amountMinor = 1300L))
            b.saveEntry(peer, expense.copy(amountMinor = 1400L))
            a.sync.synchronize(remote)
            b.sync.synchronize(remote)
            val conflict = b.sync.conflicts.first().single()
            assertEquals(1300L, conflict.remote?.entry?.amountMinor)
            assertEquals(1400L, entry(b, expense.note).second.amountMinor)
            b.sync.resolve(conflict, keepLocal = true)
            b.sync.synchronize(remote)
            a.sync.synchronize(remote)
            assertEquals(1400L, entry(a, expense.note).second.amountMinor)

            b.saveEntry(entry(b, expense.note).first, expense.copy(amountMinor = 1550L))
            a.deleteEntry(entry(a, expense.note).first)
            a.sync.synchronize(remote)
            b.sync.synchronize(remote)
            val deletion = b.sync.conflicts.first().single()
            assertTrue(deletion.remote?.deleted == true)
            assertEquals(1550L, entry(b, expense.note).second.amountMinor)
            b.sync.resolve(deletion, keepLocal = false)
            b.sync.synchronize(remote)
            assertFalse(b.snapshots.first().entries.any { it.second.note == expense.note })
            assertNotNull(dbB.ledgerDao().record(first.id))
            assertTrue(requireNotNull(dbB.ledgerDao().record(first.id)).record.deleted)

            a.deleteEntry(entry(a, "断线后新增").first)
            a.sync.synchronize(remote)
            val final = b.sync.synchronize(remote)
            assertEquals(1, final.removed)
            assertEquals(1, b.snapshots.first().entries.size)
            assertEquals(1, a.snapshots.first().drafts.size)
            assertEquals(0, b.sync.pending.first())
        } finally {
            dbA.close()
            dbB.close()
            dbC.close()
            app.deleteDatabase(name)
        }
    }

    private suspend fun entry(repo: LedgerRepository, note: String) =
        repo.snapshots.first().entries.single { it.second.note == note }

    private suspend fun expectFailure(code: String, work: suspend () -> Unit) {
        try {
            work()
            error("Expected a sync failure of type $code")
        } catch (e: SyncFailure) {
            assertEquals(code, e.code)
        }
    }
}
