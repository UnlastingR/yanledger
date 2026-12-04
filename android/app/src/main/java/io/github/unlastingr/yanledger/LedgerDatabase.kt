package io.github.unlastingr.yanledger

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "records")
internal data class LedgerRow(
    @PrimaryKey val id: String,
    val payload: String,
    @ColumnInfo(defaultValue = "0") val revision: Long = 0,
) {
    val record: Record get() = ledgerJson.decodeFromString(payload)
}

@Entity(tableName = "drafts", indices = [Index(value = ["stableKey"], unique = true), Index(value = ["weakKey"]), Index(value = ["occurrenceKey"])])
internal data class DraftRow(
    @PrimaryKey val id: String,
    val payload: String?,
    val stableKey: String?,
    val weakKey: String?,
    val occurrenceKey: String?,
    val source: String,
    val possibleDuplicate: Boolean,
    val createdAt: Long,
) {
    val candidate: Candidate? get() = payload?.let { ledgerJson.decodeFromString(it) }
}

@Dao
internal interface LedgerDao {
    @Query("SELECT * FROM records")
    fun recordsFlow(): Flow<List<LedgerRow>>

    @Query("SELECT * FROM records")
    suspend fun records(): List<LedgerRow>

    @Query("SELECT * FROM records WHERE id = :id")
    suspend fun record(id: String): LedgerRow?

    @Upsert suspend fun put(row: LedgerRow)

    @Query("DELETE FROM records WHERE id = :id")
    suspend fun delete(id: String)

    @Query("SELECT * FROM drafts WHERE payload IS NOT NULL ORDER BY createdAt DESC, id")
    fun draftsFlow(): Flow<List<DraftRow>>

    @Query("SELECT * FROM drafts WHERE id = :id AND payload IS NOT NULL")
    suspend fun draft(id: String): DraftRow?

    @Query("SELECT EXISTS(SELECT 1 FROM drafts WHERE stableKey = :key)")
    suspend fun seenReference(key: String): Boolean

    @Query(
        """SELECT EXISTS(SELECT 1 FROM drafts WHERE weakKey = :key
           AND (:reference IS NULL OR stableKey IS NULL OR substr(stableKey, 1, instr(stableKey, ':')) !=
                substr(:reference, 1, instr(:reference, ':'))))""",
    )
    suspend fun seenWeakKey(key: String, reference: String?): Boolean

    @Query(
        """SELECT EXISTS(SELECT 1 FROM drafts WHERE occurrenceKey = :key
           AND ((source = 'bank_sms' AND :source != 'bank_sms') OR (source != 'bank_sms' AND :source = 'bank_sms')))""",
    )
    suspend fun seenBankMatch(key: String, source: String): Boolean

    @Insert suspend fun insert(row: DraftRow)

    @Query("UPDATE drafts SET payload = NULL WHERE id = :id")
    suspend fun completeDraft(id: String)

    @Query("DELETE FROM drafts WHERE id = :id")
    suspend fun dropDraft(id: String)
}

@Database(
    entities = [LedgerRow::class, DraftRow::class, OutboxRow::class, ConflictRow::class, SyncCursor::class],
    version = 2,
)
internal abstract class LedgerDatabase : RoomDatabase() {
    abstract fun ledgerDao(): LedgerDao
    abstract fun syncDao(): SyncDao
}
