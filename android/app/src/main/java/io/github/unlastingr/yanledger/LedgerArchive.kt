package io.github.unlastingr.yanledger

import java.io.InputStream
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException

internal const val MAX_ARCHIVE_BYTES = 4 * 1024 * 1024
private const val MAX_ARCHIVE_RECORDS = 15_000

@Serializable
internal data class LedgerArchive(val schemaVersion: Int, val records: List<Record>)

internal data class ArchiveImportResult(val added: Int, val alreadyPresent: Int)

internal fun readArchive(input: InputStream): LedgerArchive {
    val bytes = readBounded(input, MAX_ARCHIVE_BYTES, "账本文件超过 4 MiB")
    val archive = try {
        ledgerJson.decodeFromString<LedgerArchive>(strictUtf8(bytes))
    } catch (_: SerializationException) {
        throw IllegalArgumentException("账本 JSON 或字段格式无效")
    }
    require(archive.schemaVersion == 1) { "此版本不支持该账本格式" }
    validateArchiveRecords(archive.records)
    return archive
}

internal fun writeArchive(records: List<Record>): ByteArray {
    require(records.size <= MAX_ARCHIVE_RECORDS) { "账本记录超过 15000 条" }
    val bytes = ledgerJson.encodeToString(LedgerArchive(1, records.sortedBy { it.id })).toByteArray()
    require(bytes.size <= MAX_ARCHIVE_BYTES) { "账本文件超过 4 MiB" }
    return bytes
}

internal fun validateArchiveRecords(records: List<Record>) {
    require(records.size <= MAX_ARCHIVE_RECORDS) { "账本记录超过 15000 条" }
    require(records.map { it.id }.toSet().size == records.size) { "账本文件有重复记录编号" }
    val accounts = defaultAccounts + records.mapNotNull { record -> record.account?.let { record.id to it } }
    for (record in records) {
        require(idPattern.matches(record.id) && record.id !in defaultAccounts && record.createdAt >= 0 && !record.deleted &&
            (record.origin == null || Source.fromKey(record.origin) != null)) { "账本记录数据无效" }
        when (record.kind) {
            "account" -> {
                val account = requireNotNull(record.account) { "账户字段缺失" }
                require(record.entry == null && record.origin == null &&
                    Currency.entries.any { it.name == account.currency } &&
                    account.name.isNotBlank() && account.name.codePointCount(0, account.name.length) <= 32 &&
                    '\u0000' !in account.name) { "账户字段无效" }
            }
            "entry" -> {
                val entry = requireNotNull(record.entry) { "账单字段缺失" }
                require(record.account == null && EntryType.entries.any { it.wire == entry.type }) { "账单字段无效" }
                entry.validate(accounts)
            }
            else -> throw IllegalArgumentException("账本记录类型未知")
        }
    }
}
