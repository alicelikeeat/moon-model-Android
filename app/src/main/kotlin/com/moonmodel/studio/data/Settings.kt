package com.moonmodel.studio.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.moonmodel.studio.core.ai.ClaudeService
import com.moonmodel.studio.core.scene.TargetProfile
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** API Key 用 Android Keystore 的 AES-GCM 密钥加密后存储（对应 iOS 钥匙串）。 */
class SecureStore(context: Context) {
    private val prefs = context.getSharedPreferences("secure", Context.MODE_PRIVATE)
    private val alias = "moonstudio-api-key"

    private fun key(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getKey(alias, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .build(),
        )
        return gen.generateKey()
    }

    fun get(name: String): String? = runCatching {
        val raw = prefs.getString(name, null) ?: return null
        val bytes = Base64.decode(raw, Base64.NO_WRAP)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, bytes, 0, 12))
        String(cipher.doFinal(bytes, 12, bytes.size - 12), Charsets.UTF_8)
    }.getOrNull()

    fun set(name: String, value: String) {
        if (value.isEmpty()) { prefs.edit().remove(name).apply(); return }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key())
        val out = cipher.iv + cipher.doFinal(value.toByteArray(Charsets.UTF_8))
        prefs.edit().putString(name, Base64.encodeToString(out, Base64.NO_WRAP)).apply()
    }
}

class SettingsStore(context: Context) {
    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)
    private val secure = SecureStore(context)

    private val _model = MutableStateFlow(prefs.getString("model", ClaudeService.DEFAULT_MODEL) ?: ClaudeService.DEFAULT_MODEL)
    val model: StateFlow<String> = _model
    private val _profile = MutableStateFlow(runCatching { TargetProfile.valueOf(prefs.getString("profile", "mobile")!!) }.getOrDefault(TargetProfile.mobile))
    val profile: StateFlow<TargetProfile> = _profile
    private val _hasKey = MutableStateFlow(!secure.get(KEY).isNullOrEmpty())
    val hasKey: StateFlow<Boolean> = _hasKey

    fun setModel(m: String) { prefs.edit().putString("model", m).apply(); _model.value = m }
    fun setProfile(p: TargetProfile) { prefs.edit().putString("profile", p.name).apply(); _profile.value = p }
    fun apiKey(): String = secure.get(KEY) ?: ""
    fun setApiKey(k: String) { secure.set(KEY, k.trim()); _hasKey.value = k.isNotBlank() }

    companion object { const val KEY = "anthropic-api-key" }
}
