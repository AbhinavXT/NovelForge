package com.abhinavxt.novelforge.data.server

import android.content.Context
import com.abhinavxt.novelforge.data.sync.KeystoreSecretStore
import com.abhinavxt.novelforge.data.sync.SecretStore

/**
 * Passwords and API keys of configured servers, keyed by server id. Backed by the Keystore
 * AES-GCM store in the `servers_secret` preferences file (excluded from backups).
 */
class ServerSecrets(private val store: SecretStore) {
    constructor(context: Context) : this(KeystoreSecretStore(context, "servers_secret", "novelforge_server_secret_v1"))

    fun get(serverId: String): String? = store.get(KEY + serverId)
    fun put(serverId: String, secret: String) = store.put(KEY + serverId, secret)
    fun remove(serverId: String) = store.put(KEY + serverId, null)

    private companion object { const val KEY = "srv_" }
}
