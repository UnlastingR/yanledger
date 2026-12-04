package io.github.unlastingr.yanledger

import androidx.room.withTransaction
import kotlinx.coroutines.flow.combine

internal data class LedgerSnapshot(
    val rows: List<LedgerRow> = emptyList(),
    val drafts: List<DraftRow> = emptyList(),
) {
    val accounts: Map<String, Account> = defaultAccounts + rows.mapNotNull { row ->
        row.record.account?.let { row.id to it }
    }.sortedBy { it.second.name }.toMap()

    val entries: List<Pair<LedgerRow, Entry>> = rows.mapNotNull { row ->
        row.record.entry?.let { row to it }
    }.sortedWith(compareByDescending<Pair<LedgerRow, Entry>> { it.second.date }
        .thenByDescending { it.first.record.createdAt }.thenBy { it.first.id })
}

internal class LedgerRepository(private val db: LedgerDatabase) {
    private val dao = db.ledgerDao()
    val sync = LedgerSync(db)
    val snapshots = combine(dao.recordsFlow(), dao.draftsFlow(), ::LedgerSnapshot)

    suspend fun createAccount(name: String, currency: Currency) = db.withTransaction {
        val cleanName = name.trim()
        require(cleanName.isNotEmpty() && cleanName.codePointCount(0, cleanName.length) <= 32 &&
            '\u0000' !in cleanName) { "账户名称需为 1 至 32 个字符" }
        sync.stage(Record(newId(), "account", account = Account(cleanName, currency.name)))
    }

    suspend fun saveEntry(expected: LedgerRow?, entry: Entry, draft: DraftRow? = null) = db.withTransaction {
        entry.validate(LedgerSnapshot(dao.records()).accounts)
        if (expected != null) {
            require(draft == null) { "请重新打开账单" }
            val current = editable(expected)
            sync.stage(current.record.copy(entry = entry), current)
        } else {
            if (draft != null) require(dao.draft(draft.id) == draft) { "该草稿已处理，请重新打开列表" }
            sync.stage(Record(newId(), "entry", entry = entry, origin = draft?.candidate?.source,
                createdAt = System.currentTimeMillis()))
            if (draft != null) dao.completeDraft(draft.id)
        }
    }

    suspend fun deleteEntry(expected: LedgerRow) = db.withTransaction {
        val current = editable(expected)
        sync.stage(Record(current.id, "entry", deleted = true), current)
    }

    private suspend fun editable(expected: LedgerRow): LedgerRow {
        val current = requireNotNull(dao.record(expected.id)) { "账单已变动，请重新打开" }
        require(current.payload == expected.payload && current.record.entry != null && !sync.hasConflict(expected.id)) {
            "账单已变动，请重新打开或先处理同步冲突"
        }
        return current
    }

    suspend fun capture(candidate: Candidate): Boolean = db.withTransaction {
        val reference = candidate.stableKey
        if (reference != null && dao.seenReference(reference)) return@withTransaction false
        val weak = candidate.weakKey()
        val occurrence = candidate.occurrenceKey()
        val similar = (weak != null && dao.seenWeakKey(weak, reference)) ||
            (occurrence != null && dao.seenBankMatch(occurrence, candidate.source))
        dao.insert(DraftRow(newId(), ledgerJson.encodeToString(candidate), reference, weak,
            occurrence, candidate.source, similar,
            System.currentTimeMillis()))
        true
    }

    suspend fun discard(draft: DraftRow) = db.withTransaction {
        require(dao.draft(draft.id) == draft) { "该草稿已处理，请重新打开列表" }
        // Keep only a hashed reference for dismissed duplicates. Unreferenced
        // drafts can be removed completely when dismissed.
        if (draft.stableKey == null) dao.dropDraft(draft.id) else dao.completeDraft(draft.id)
    }

    suspend fun exportLedger(): ByteArray = writeArchive(dao.records().map(LedgerRow::record).filterNot(Record::deleted))

    suspend fun importLedger(archive: LedgerArchive): ArchiveImportResult = db.withTransaction {
        require(archive.schemaVersion == 1) { "此版本不支持该账本格式" }
        validateArchiveRecords(archive.records)
        val existing = dao.records().associate { it.id to it.record }
        val additions = archive.records.filter { incoming ->
            val saved = existing[incoming.id]
            require(saved == null || saved == incoming) { "有相同编号的记录内容不同，未导入任何数据" }
            saved == null
        }
        additions.forEach { sync.stage(it) }
        ArchiveImportResult(additions.size, archive.records.size - additions.size)
    }

}
