package com.remotepower

import android.content.Context
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

/** Guarda as máquinas (incluindo palavras-passe) cifradas com o Android Keystore. */
class MachineStore(context: Context) {
    private val prefs = EncryptedSharedPreferences.create(
        context,
        "machines_secure",
        MasterKey.Builder(context).setKeyScheme(MasterKey.KeyScheme.AES256_GCM).build(),
        EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
        EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
    )

    fun load(): List<Machine> =
        prefs.getString("list", null)?.let { runCatching { Machine.listFromJson(it) }.getOrNull() } ?: emptyList()

    fun save(list: List<Machine>) {
        prefs.edit().putString("list", Machine.listToJson(list)).apply()
    }
}
