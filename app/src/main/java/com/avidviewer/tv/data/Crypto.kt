package com.avidviewer.tv.data

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Encrypts provider passwords with a key that never leaves the device's Android Keystore. */
object Crypto {
    private const val ALIAS = "avid_viewer_secrets"
    private const val TRANSFORM = "AES/GCM/NoPadding"

    // Dec 17, 2026 (#62, #63): every look at a saved secret asked the Android Keystore (a call into the system) on the
    // screen's thread; on a TV short of memory one took 8 s inside a remote press. The key and what was opened are kept
    // in memory now (only for this run; nothing new is written anywhere).
    @Volatile private var cachedKey: SecretKey? = null
    private val opened = object : LinkedHashMap<String, String>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, String>?) = size > 64
    }

    private fun key(): SecretKey = cachedKey ?: synchronized(this) { cachedKey ?: makeKey().also { cachedKey = it } }

    private fun makeKey(): SecretKey {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (ks.getEntry(ALIAS, null) as? KeyStore.SecretKeyEntry)?.let { return it.secretKey }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    /** Robolectric has no Android Keystore: tests keep values readable, marked as such. */
    private val TESTS = android.os.Build.FINGERPRINT == "robolectric"

    fun encrypt(plain: String): String {
        if (plain.isEmpty()) return ""
        if (TESTS) return "test:$plain"
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, key())
        val iv = Base64.encodeToString(c.iv, Base64.NO_WRAP)
        val body = Base64.encodeToString(c.doFinal(plain.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
        return "$iv:$body"
    }

    fun decrypt(stored: String): String = try {
        if (stored.isEmpty()) "" else if (TESTS && stored.startsWith("test:")) stored.removePrefix("test:") else {
            synchronized(opened) { opened[stored] } ?: run {
                val parts = stored.split(":")
                val c = Cipher.getInstance(TRANSFORM)
                c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, Base64.decode(parts[0], Base64.NO_WRAP)))
                String(c.doFinal(Base64.decode(parts[1], Base64.NO_WRAP)), Charsets.UTF_8).also { synchronized(opened) { opened[stored] = it } }
            }
        }
    } catch (e: Exception) {
        ""
    }
}
