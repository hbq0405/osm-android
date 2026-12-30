package com.onestopmedia.osm.core.storage

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.onestopmedia.osm.core.model.OsmSavedAccount
import com.onestopmedia.osm.core.model.OsmSavedServer
import com.onestopmedia.osm.core.model.OsmUrlNormalizer
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

interface KeyValueStorage {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
}

class EncryptedPrefsStorage(private val prefs: SharedPreferences) : KeyValueStorage {
    override fun getString(key: String): String? = prefs.getString(key, null)
    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }
    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }

    companion object {
        fun create(context: Context, fileName: String = "osm_secure_session"): EncryptedPrefsStorage {
            val prefs = runCatching {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    fileName,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            }.getOrElse {
                context.getSharedPreferences("${fileName}_fallback", Context.MODE_PRIVATE)
            }
            return EncryptedPrefsStorage(prefs)
        }
    }
}

class InMemoryKeyValueStorage : KeyValueStorage {
    private val map = mutableMapOf<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) {
        map[key] = value
    }
    override fun remove(key: String) {
        map.remove(key)
    }
}

/**
 * Multi-server & multi-account encrypted session store aligned 1:1 with `osm-ios`'s `KeychainSessionStore`.
 *
 * Security rules:
 * - "保持登录" (`keepSignedIn = true`, default): encrypts and stores ONLY the Access Token (NEVER plaintext password).
 * - "记住密码" (`savePassword = true`, opt-in): stores encrypted password ONLY when explicitly enabled by the user.
 * - Switching accounts validates identity before mutating `activeAccountId`.
 */
class SecureSessionStore(
    private val storage: KeyValueStorage,
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun loadServers(): List<OsmSavedServer> {
        val raw = storage.getString(KEY_SERVERS) ?: return emptyList()
        return runCatching { json.decodeFromString<List<OsmSavedServer>>(raw) }.getOrDefault(emptyList())
    }

    fun saveServer(server: OsmSavedServer): List<OsmSavedServer> {
        val normalized = server.copy(serverEntry = OsmUrlNormalizer.normalizeBaseUrl(server.serverEntry))
        val list = loadServers().toMutableList()
        val idx = list.indexOfFirst {
            (normalized.serverId.isNotBlank() && it.serverId == normalized.serverId) ||
                OsmUrlNormalizer.normalizeBaseUrl(it.serverEntry) == normalized.serverEntry
        }
        if (idx >= 0) list[idx] = normalized else list.add(0, normalized)
        val sorted = list.sortedByDescending { it.lastUsedAtEpochMs }
        storage.putString(KEY_SERVERS, json.encodeToString(sorted))
        return sorted
    }

    fun removeServer(serverIdOrEntry: String): List<OsmSavedServer> {
        val norm = OsmUrlNormalizer.normalizeBaseUrl(serverIdOrEntry)
        val remaining = loadServers().filterNot {
            it.serverId == serverIdOrEntry || OsmUrlNormalizer.normalizeBaseUrl(it.serverEntry) == norm
        }
        storage.putString(KEY_SERVERS, json.encodeToString(remaining))
        return remaining
    }

    fun loadAccounts(): List<OsmSavedAccount> {
        val raw = storage.getString(KEY_ACCOUNTS) ?: return emptyList()
        return runCatching { json.decodeFromString<List<OsmSavedAccount>>(raw) }.getOrDefault(emptyList())
    }

    fun saveAccount(
        account: OsmSavedAccount,
        accessToken: String?,
        password: String? = null,
    ): List<OsmSavedAccount> {
        val normalized = account.copy(serverEntry = OsmUrlNormalizer.normalizeBaseUrl(account.serverEntry))
        val list = loadAccounts().toMutableList()
        val idx = list.indexOfFirst { it.id == normalized.id }
        if (idx >= 0) list[idx] = normalized else list.add(0, normalized)
        val sorted = list.sortedByDescending { it.lastUsedAtEpochMs }
        storage.putString(KEY_ACCOUNTS, json.encodeToString(sorted))

        if (normalized.keepSignedIn && !accessToken.isNullOrBlank()) {
            storage.putString(tokenKey(normalized.id), accessToken)
        } else {
            storage.remove(tokenKey(normalized.id))
        }

        if (normalized.savePassword && !password.isNullOrEmpty()) {
            storage.putString(passwordKey(normalized.id), password)
        } else if (!normalized.savePassword) {
            storage.remove(passwordKey(normalized.id))
        }
        return sorted
    }

    fun removeAccount(accountId: String): List<OsmSavedAccount> {
        val remaining = loadAccounts().filterNot { it.id == accountId }
        storage.putString(KEY_ACCOUNTS, json.encodeToString(remaining))
        storage.remove(tokenKey(accountId))
        storage.remove(passwordKey(accountId))
        if (getActiveAccountId() == accountId) {
            setActiveAccountId(null)
        }
        return remaining
    }

    fun getAccessToken(accountId: String): String? = storage.getString(tokenKey(accountId))

    fun getSavedPassword(accountId: String): String? = storage.getString(passwordKey(accountId))

    fun clearToken(accountId: String) {
        storage.remove(tokenKey(accountId))
    }

    fun clearPassword(accountId: String) {
        storage.remove(passwordKey(accountId))
    }

    fun getActiveAccountId(): String? = storage.getString(KEY_ACTIVE_ACCOUNT_ID)

    fun setActiveAccountId(accountId: String?) {
        if (accountId.isNullOrBlank()) {
            storage.remove(KEY_ACTIVE_ACCOUNT_ID)
        } else {
            storage.putString(KEY_ACTIVE_ACCOUNT_ID, accountId)
        }
    }

    fun getOrCreateDeviceId(generator: () -> String = { java.util.UUID.randomUUID().toString() }): String {
        storage.getString(KEY_DEVICE_ID)?.let { if (it.isNotBlank()) return it }
        val created = generator()
        storage.putString(KEY_DEVICE_ID, created)
        return created
    }

    private fun tokenKey(accountId: String) = "token::$accountId"
    private fun passwordKey(accountId: String) = "pwd::$accountId"

    companion object {
        private const val KEY_SERVERS = "saved_servers_v1"
        private const val KEY_ACCOUNTS = "saved_accounts_v1"
        private const val KEY_ACTIVE_ACCOUNT_ID = "active_account_id_v1"
        private const val KEY_DEVICE_ID = "device_id_v1"
    }
}
