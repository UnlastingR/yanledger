package io.github.unlastingr.yanledger

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

private const val KEY_ALIAS = "yanledger_sync_token_v1"
private const val GCM_IV_BYTES = 12

internal class SyncPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("ledger_sync", Context.MODE_PRIVATE)

    fun address(): String? = prefs.getString("address", null)

    @Synchronized
    fun save(connection: SyncConnection) {
        val address = connection.url.toString()
        val store = keyStore()
        val key = store.getKey(KEY_ALIAS, null) as? SecretKey
            ?: KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").run {
                init(KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256).build())
                generateKey()
            }
        val codec = Cipher.getInstance("AES/GCM/NoPadding")
        codec.init(Cipher.ENCRYPT_MODE, key)
        codec.updateAAD(address.toByteArray())
        require(codec.iv.size == GCM_IV_BYTES) { "无法在设备上保护同步凭据" }
        val encrypted = Base64.getEncoder().encodeToString(codec.iv + codec.doFinal(connection.token.toByteArray()))
        require(prefs.edit().putString("address", address).putString("token", encrypted).commit()) { "保存同步配置失败" }
    }

    @Synchronized
    fun load(): SyncConnection? {
        val address = address() ?: return null
        return runCatching {
            val encrypted = Base64.getDecoder().decode(requireNotNull(prefs.getString("token", null)))
            val key = keyStore().getKey(KEY_ALIAS, null) as SecretKey
            val codec = Cipher.getInstance("AES/GCM/NoPadding")
            codec.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, encrypted.copyOfRange(0, GCM_IV_BYTES)))
            codec.updateAAD(address.toByteArray())
            SyncConnection.parse(address, codec.doFinal(encrypted, GCM_IV_BYTES, encrypted.size - GCM_IV_BYTES).decodeToString())
        }.getOrElse { throw IllegalArgumentException("无法解锁同步凭据，请重新配置。") }
    }

    @Synchronized
    fun clear() {
        require(prefs.edit().clear().commit()) { "无法清除同步配置" }
    }

    private fun keyStore(): KeyStore = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
}
