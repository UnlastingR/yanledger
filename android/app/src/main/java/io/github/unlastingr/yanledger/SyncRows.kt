package io.github.unlastingr.yanledger

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Upsert
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "sync_outbox")
internal data class OutboxRow(
    @PrimaryKey val id: String,
    val kind: String,
    val opId: String,
    val baseRevision: Long,
    val payload: String,
    val accountId: String?,
    val toAccountId: String?,
    val attempted: Boolean,
    val issue: String?,
) {
    val operation: SyncOperation get() = SyncOperation(opId, baseRevision, ledgerJson.decodeFromString(payload))

    companion object {
        fun stage(record: WireRecord, base: Long) = OutboxRow(
            record.id, record.kind, newId(), base, ledgerJson.encodeToString(record),
            record.entry?.accountId, record.entry?.toAccountId, attempted = false, issue = null,
        )
    }
}

@Entity(tableName = "sync_conflicts")
internal data class ConflictRow(
    @PrimaryKey val id: String,
    val remoteRevision: Long,
    val remotePayload: String?,
) {
    val remote: WireRecord? get() = remotePayload?.let { ledgerJson.decodeFromString(it) }
}

@Entity(tableName = "sync_cursor")
internal data class SyncCursor(
    @PrimaryKey val singleton: Int = 0,
    val ledgerId: String,
    val cursor: Long,
)

@Dao
internal interface SyncDao {
    @Query("SELECT COUNT(*) FROM sync_outbox")
    fun pendingFlow(): Flow<Int>

    @Query("SELECT * FROM sync_outbox WHERE id = :id")
    suspend fun pending(id: String): OutboxRow?

    @Query("SELECT * FROM sync_outbox WHERE issue IS NOT NULL ORDER BY id")
    fun rejectedFlow(): Flow<List<OutboxRow>>

    @Query(
        """SELECT o.* FROM sync_outbox o
           WHERE o.issue IS NULL
             AND NOT EXISTS (SELECT 1 FROM sync_conflicts c WHERE c.id = o.id)
             AND NOT EXISTS (
                 SELECT 1 FROM sync_outbox a
                 WHERE a.kind = 'account' AND a.id IN (o.accountId, o.toAccountId)
             )
           ORDER BY o.attempted DESC, o.kind, o.id LIMIT 20""",
    )
    suspend fun readyBatch(): List<OutboxRow>

    @Upsert suspend fun put(row: OutboxRow)

    @Query("DELETE FROM sync_outbox WHERE id = :id")
    suspend fun removePending(id: String)

    @Query("SELECT * FROM sync_conflicts ORDER BY id")
    fun conflictsFlow(): Flow<List<ConflictRow>>

    @Query("SELECT * FROM sync_conflicts WHERE id = :id")
    suspend fun conflict(id: String): ConflictRow?

    @Upsert suspend fun put(row: ConflictRow)

    @Query("DELETE FROM sync_conflicts WHERE id = :id")
    suspend fun removeConflict(id: String)

    @Query("SELECT * FROM sync_cursor WHERE singleton = 0")
    suspend fun cursor(): SyncCursor?

    @Upsert suspend fun put(row: SyncCursor)
}

internal val syncMigration = object : Migration(1, 2) {
    override fun migrate(db: SupportSQLiteDatabase) {
        db.execSQL("ALTER TABLE records ADD COLUMN revision INTEGER NOT NULL DEFAULT 0")
        db.execSQL(
            """CREATE TABLE sync_outbox (id TEXT NOT NULL PRIMARY KEY, kind TEXT NOT NULL, opId TEXT NOT NULL,
                baseRevision INTEGER NOT NULL, payload TEXT NOT NULL, accountId TEXT, toAccountId TEXT,
                attempted INTEGER NOT NULL, issue TEXT)""",
        )
        db.execSQL(
            "CREATE TABLE sync_conflicts (id TEXT NOT NULL PRIMARY KEY, remoteRevision INTEGER NOT NULL, remotePayload TEXT)",
        )
        db.execSQL("CREATE TABLE sync_cursor (singleton INTEGER NOT NULL PRIMARY KEY, ledgerId TEXT NOT NULL, cursor INTEGER NOT NULL)")
    }
}
