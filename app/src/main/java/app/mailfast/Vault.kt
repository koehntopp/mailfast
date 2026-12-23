package app.mailfast

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.core.content.edit
import app.mailfast.core.Credentials
import app.mailfast.core.PendingSignIn
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Stores sign-in secrets encrypted with a key that never leaves the phone's Keystore. */
class Vault(context: Context) {
    private val prefs = context.getSharedPreferences("vault", Context.MODE_PRIVATE)

    private fun key(): SecretKey {
        val store = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore").apply {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build())
        }.generateKey()
    }

    private fun read(name: String): JSONObject? = runCatching {
        val (iv, data) = prefs.getString(name, null)!!.split(":").map { Base64.decode(it, Base64.NO_WRAP) }
        val cipher = Cipher.getInstance(MODE).apply { init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, iv)) }
        JSONObject(String(cipher.doFinal(data)))
    }.getOrNull()

    // Written to disk before returning, because a renewed token replaces one that no longer works.
    private fun write(name: String, value: JSONObject?) = prefs.edit(commit = true) {
        if (value == null) remove(name) else {
            val cipher = Cipher.getInstance(MODE).apply { init(Cipher.ENCRYPT_MODE, key()) }
            putString(name, listOf(cipher.iv, cipher.doFinal(value.toString().toByteArray())).joinToString(":") { Base64.encodeToString(it, Base64.NO_WRAP) })
        }
    }

    var credentials: Credentials?
        get() = read("credentials")?.let(Credentials::of)
        set(value) = write("credentials", value?.json())

    /** Kept on disk because Android may close the app while the browser is open. */
    var pending: PendingSignIn?
        get() = read("pending")?.let(PendingSignIn::of)
        set(value) = write("pending", value?.json())

    init { if (prefs.contains("token")) prefs.edit { remove("token") } } // the API token of version 1.0

    private companion object {
        const val ALIAS = "mailfast-token"
        const val MODE = "AES/GCM/NoPadding"
    }
}
