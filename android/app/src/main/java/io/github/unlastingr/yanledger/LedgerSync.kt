package io.github.unlastingr.yanledger

import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class SyncProgress(val pushed: Int, val pulled: Int, val removed: Int, val more: Boolean)

internal class LedgerSync(private val db: LedgerDatabase) {
    private val records = db.ledgerDao()
    private val queue = db.syncDao()
    private val runLock = Mutex()
    val pending = queue.pendingFlow()
    val conflicts = queue.conflictsFlow()
    val rejected = queue.rejectedFlow()

    // Called by local writers inside their Room transaction.
    suspend fun stage(record: Record, current: LedgerRow? = null) {
        val revision = current?.revision ?: 0
        val pending = queue.pending(record.id)
        if (record.deleted && revision == 0L && pending?.attempted != true) {
            queue.removePending(record.id)
            records.delete(record.id)
            return
        }
        records.put(LedgerRow(record.id, ledgerJson.encodeToString(record), revision))
        if (pending?.attempted != true) queue.put(OutboxRow.stage(record.wire(), revision))
    }

    suspend fun hasConflict(id: String): Boolean = queue.conflict(id) != null

    suspend fun synchronize(remote: LedgerRemote): SyncProgress = runLock.withLock {
        val previous = queue.cursor()
        val head = remote.pull(previous?.ledgerId, previous?.cursor ?: 0, limit = 1)
        validatePage(head, previous?.ledgerId, previous?.cursor ?: 0, 1)
        var state = previous ?: bind(head.ledgerId)

        var pushed = 0
        for (batchNumber in 1..8) {
            val batch = db.withTransaction {
                queue.readyBatch().also { rows ->
                    rows.filterNot { it.attempted }.forEach { queue.put(it.copy(attempted = true)) }
                }
            }
            if (batch.isEmpty()) break
            val replies = remote.push(state.ledgerId, batch.map { it.operation })
            requireSync(replies.map { it.opId } == batch.map { it.opId })
            db.withTransaction {
                batch.zip(replies).forEach { (sent, reply) ->
                    requireSync(queue.pending(sent.id)?.opId == sent.opId)
                    val current = records.record(sent.id) ?: throw SyncFailure("invalid_response")
                    val change = reply.change
                    val problem = reply.error
                    when {
                        change != null && problem == null -> {
                            acknowledge(sent, current, change)
                            pushed++
                        }
                        problem?.code == "revision_conflict" && change == null -> {
                            problem.current?.let { checkChange(it, sent.id) }
                            addConflict(sent.id, problem.current)
                        }
                        problem != null && change == null && problem.code in setOf("invalid_record", "operation_reused") -> {
                            // The server explicitly declined this immutable request. A local edit can replace it.
                            if (current.record.wire() != sent.operation.record) {
                                queue.removePending(sent.id)
                                stage(current.record, current)
                            } else {
                                queue.put(sent.copy(attempted = false, issue = problem.code))
                            }
                        }
                        else -> throw SyncFailure("invalid_response")
                    }
                }
            }
        }

        var pulled = 0
        var removed = 0
        var more = false
        for (pageNumber in 1..10) {
            val page = remote.pull(state.ledgerId, state.cursor, limit = 100)
            validatePage(page, state.ledgerId, state.cursor, 100)
            val next = state.copy(cursor = page.cursor)
            db.withTransaction {
                page.changes.forEach { change -> if (ingest(change)) removed++ }
                queue.put(next)
            }
            state = next
            pulled += page.changes.size
            more = page.hasMore
            if (!more) break
        }
        SyncProgress(pushed, pulled, removed, more || queue.readyBatch().isNotEmpty())
    }

    private suspend fun bind(ledgerId: String): SyncCursor = db.withTransaction {
        val state = SyncCursor(ledgerId = ledgerId, cursor = 0)
        // Version-1 installs already have confirmed rows but no outbox.
        for (row in records.records()) {
            if (queue.pending(row.id) == null && !row.record.deleted) queue.put(OutboxRow.stage(row.record.wire(), 0))
        }
        queue.put(state)
        state
    }

    suspend fun resolve(expected: ConflictRow, keepLocal: Boolean) = runLock.withLock {
        db.withTransaction {
            require(queue.conflict(expected.id) == expected) { "服务端版本已变化，请重新打开冲突" }
            val local = requireNotNull(records.record(expected.id)) { "找不到本机版本" }
            val other = expected.remote
            if (keepLocal) {
                require(local.record.kind != "account" || expected.remoteRevision == 0L) {
                    "同编号账户已存在，请采用服务端账户"
                }
                queue.removePending(local.id)
                stage(local.record, local.copy(revision = expected.remoteRevision))
            } else {
                when {
                    other == null -> {
                        require(local.record.kind != "account" || !accountInUse(local.id)) { "此账户仍有本机账单，无法移除" }
                        records.delete(local.id)
                    }
                    else -> {
                        require(other.kind == local.record.kind) { "记录类型不同，无法应用服务端版本" }
                        val currentCurrency = local.record.account?.currency
                        require(currentCurrency == other.account?.currency || !accountInUse(local.id)) {
                            "服务端账户币种不同，请先处理本机关联账单"
                        }
                        applyRemote(other, expected.remoteRevision, local)
                    }
                }
                queue.removePending(local.id)
            }
            queue.removeConflict(local.id)
        }
    }

    private suspend fun accountInUse(id: String): Boolean =
        records.records().any { row -> row.record.entry?.let { it.accountId == id || it.toAccountId == id } == true }

    private suspend fun acknowledge(sent: OutboxRow, row: LedgerRow, change: SyncChange) {
        checkChange(change, sent.id)
        requireSync(change.opId == sent.opId && change.revision > sent.baseRevision &&
            change.record == sent.operation.record)
        val updated = row.copy(revision = change.revision)
        records.put(updated)
        queue.removePending(sent.id)
        if (row.record.wire() != change.record) stage(row.record, updated)
    }

    private suspend fun ingest(change: SyncChange): Boolean {
        val id = change.record.id
        checkChange(change, id)
        val local = records.record(id)
        if (local != null && local.revision >= change.revision) return false
        val pending = queue.pending(id)
        if (pending == null) {
            requireSync(local == null || local.record.kind == change.record.kind)
            applyRemote(change.record, change.revision, local)
            return change.record.deleted && local?.record?.entry != null
        } else if (pending.attempted && pending.opId == change.opId && local != null) {
            acknowledge(pending, local, change)
        } else {
            addConflict(id, change)
        }
        return false
    }

    private suspend fun applyRemote(record: WireRecord, revision: Long, previous: LedgerRow?) {
        record.entry?.let { entry ->
            val from = account(entry.accountId)
            val to = entry.toAccountId.takeIf(String::isNotEmpty)?.let { account(it) }
            val accounts = listOfNotNull(from, to).toMap()
            requireSync(runCatching { entry.validate(accounts) }.isSuccess)
        }
        records.put(LedgerRow(record.id, ledgerJson.encodeToString(record.local(previous?.record)), revision))
    }

    private suspend fun account(id: String): Pair<String, Account>? =
        (defaultAccounts[id] ?: records.record(id)?.record?.account)?.let { id to it }

    private suspend fun addConflict(id: String, remote: SyncChange?) {
        val revision = remote?.revision ?: 0
        if ((queue.conflict(id)?.remoteRevision ?: -1) < revision) {
            queue.put(ConflictRow(id, revision, remote?.record?.let { ledgerJson.encodeToString(it) }))
        }
    }

    private fun validatePage(page: SyncPage, expected: String?, after: Long, limit: Int) {
        if (expected != null && page.ledgerId != expected) throw SyncFailure("ledger_mismatch")
        requireSync(idPattern.matches(page.ledgerId) && page.changes.size <= limit && page.cursor >= after &&
            page.cursor - after == page.changes.size.toLong() && (!page.hasMore || page.changes.size == limit))
        page.changes.forEachIndexed { index, change ->
            requireSync(change.revision == after + index + 1)
            checkChange(change, change.record.id)
        }
    }

    private fun checkChange(change: SyncChange, expectedID: String) {
        val record = change.record
        requireSync(change.revision > 0 && idPattern.matches(change.opId) && record.id == expectedID &&
            idPattern.matches(record.id) && record.id !in defaultAccounts && record.createdAt >= 0)
        when (record.kind) {
            "entry" -> {
                requireSync(record.account == null && record.deleted == (record.entry == null))
                if (record.deleted) requireSync(record.createdAt == 0L)
                record.entry?.let { entry ->
                    requireSync(idPattern.matches(entry.accountId) &&
                        (entry.toAccountId.isEmpty() || idPattern.matches(entry.toAccountId)) &&
                        Currency.entries.any { it.name == entry.currency })
                    val placeholder = Account("", entry.currency)
                    requireSync(runCatching {
                        entry.validate(mapOf(entry.accountId to placeholder, entry.toAccountId to placeholder))
                    }.isSuccess)
                }
            }
            "account" -> {
                val account = record.account ?: throw SyncFailure("invalid_response")
                requireSync(!record.deleted && record.createdAt == 0L && record.entry == null &&
                    account.name.isNotBlank() && account.name.codePointCount(0, account.name.length) <= 32 &&
                    '\u0000' !in account.name && Currency.entries.any { it.name == account.currency })
            }
            else -> throw SyncFailure("invalid_response")
        }
    }
}
