package io.github.unlastingr.yanledger

import kotlinx.serialization.Serializable

@Serializable
internal data class WireRecord(
    val id: String,
    val kind: String,
    val deleted: Boolean = false,
    val createdAt: Long = 0,
    val account: Account? = null,
    val entry: Entry? = null,
) {
    fun local(previous: Record?) = Record(id, kind, account, entry, previous?.origin, createdAt, deleted)
}

// Only these fields cross the wire. Drafts, recognition metadata and permissions stay on device.
internal fun Record.wire() = WireRecord(id, kind, deleted, createdAt, account, entry)

@Serializable
internal data class SyncOperation(val opId: String, val baseRevision: Long, val record: WireRecord)

@Serializable
internal data class SyncChange(val revision: Long, val opId: String, val record: WireRecord)

@Serializable
internal data class SyncProblem(val code: String, val current: SyncChange? = null)

@Serializable
internal data class SyncReply(val opId: String, val change: SyncChange? = null, val error: SyncProblem? = null)

@Serializable
internal data class PushRequest(val operations: List<SyncOperation>)

@Serializable
internal data class PushResponse(val results: List<SyncReply>)

@Serializable
internal data class SyncPage(val ledgerId: String, val cursor: Long, val hasMore: Boolean, val changes: List<SyncChange>)

internal interface LedgerRemote {
    suspend fun pull(ledgerId: String?, after: Long, limit: Int): SyncPage
    suspend fun push(ledgerId: String, operations: List<SyncOperation>): List<SyncReply>
}

internal class SyncFailure(val code: String) : IllegalArgumentException(when (code) {
    "unauthorized" -> "服务端拒绝凭据，请重新核对。本机账本已保留。"
    "ledger_mismatch" -> "此安装已绑定另一账本。请使用原账本的凭据。本机数据没有上传。"
    "cursor_ahead" -> "服务端版本落后于本机游标，请核对服务端备份。本机账本已保留。"
    "invalid_response" -> "同步响应无法校验。未校验的数据未应用到本机。"
    "network" -> "连接服务端失败，请检查网络、HTTPS 证书和地址。本机账本已保留。"
    else -> "服务端未完成同步，请稍后重试。本机账本已保留。"
})

internal fun requireSync(condition: Boolean) {
    if (!condition) throw SyncFailure("invalid_response")
}
