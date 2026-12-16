package dev.steward

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class Settings(context: Context) {
    private val prefs = context.getSharedPreferences("steward", Context.MODE_PRIVATE)
    private val key: SecretKey by lazy {
        val alias = "steward.v1"
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        store.getKey(alias, null) as? SecretKey ?: KeyGenerator.getInstance("AES", "AndroidKeyStore").run {
            init(KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
            generateKey()
        }
    }

    private fun encrypt(value: String): String {
        if (value.isBlank()) return ""
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.ENCRYPT_MODE, key)
            Base64.encodeToString(iv + doFinal(value.toByteArray()), Base64.NO_WRAP)
        }
    }

    private fun secret(name: String): String {
        val encoded = prefs.getString(name, "").orEmpty()
        if (encoded.isBlank()) return ""
        val bytes = Base64.decode(encoded, Base64.NO_WRAP)
        return Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, bytes, 0, 12))
            doFinal(bytes, 12, bytes.size - 12).decodeToString()
        }
    }

    var treeUri: String
        get() = prefs.getString("treeUri", "").orEmpty()
        set(value) { prefs.edit().putString("treeUri", value).apply() }

    fun read() = Options(
        prefs.getStringSet("apps", emptySet())!!.toSet(),
        prefs.getStringSet("blocked", setOf("com.hihonor.hiboard"))!!.toSet(),
        prefs.getBoolean("auto", false), prefs.getBoolean("ui", false),
        secret("api"), prefs.getString("model", null)?.takeIf { it.isNotBlank() } ?: Options.DEFAULT_MODEL,
        prefs.getString("phone", "")!!, prefs.getString("pc", "")!!, secret("token"),
        prefs.getString("limit", null)?.toDoubleOrNull(),
        prefs.getBoolean("overwriteDraft", false), treeUri,
        reasoningEffort = prefs.getString("reasoningEffort", null)?.takeIf { it in Options.REASONING_EFFORTS }
            ?: Options.DEFAULT_REASONING_EFFORT,
        workscreenOnly = prefs.getBoolean("workscreenOnly", false),
        autoStartWorkDisplay = prefs.getBoolean("autoStartWorkDisplay", false),
        dailyTokenBudget = if (prefs.contains("dailyTokenBudget")) prefs.getLong("dailyTokenBudget", 0L) else null,
        dailyCallLimit = prefs.getInt("dailyCallLimit", Options.DEFAULT_DAILY_CALL_LIMIT)
    )

    fun save(o: Options) {
        o.validate()
        prefs.edit().putStringSet("apps", o.packages).putStringSet("blocked", o.blocked)
            .putBoolean("auto", o.auto).putBoolean("ui", o.ui)
            .putString("api", encrypt(o.apiKey)).putString("model", o.model)
            .putString("reasoningEffort", o.reasoningEffort)
            .putBoolean("overwriteDraft", o.overwriteDraft)
            .putBoolean("workscreenOnly", o.workscreenOnly)
            .putBoolean("autoStartWorkDisplay", o.autoStartWorkDisplay)
            .putInt("dailyCallLimit", o.dailyCallLimit)
            .apply {
                if (o.dailyTokenBudget == null) remove("dailyTokenBudget")
                else putLong("dailyTokenBudget", o.dailyTokenBudget)
            }
            .putString("treeUri", o.treeUri)
            .putString("phone", o.phoneIp).putString("pc", o.pcIp).putString("token", encrypt(o.token))
            .putString("limit", o.limit?.toString()).apply()
    }
}
