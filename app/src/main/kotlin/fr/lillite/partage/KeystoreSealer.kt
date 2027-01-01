package fr.lillite.partage

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import fr.lillite.partage.ed2k.SecretSealer
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * NF-09: AES-256-GCM with a key generated inside the Android Keystore (it never leaves the
 * secure hardware). Sealed data: 12-byte IV, then the ciphertext and its tag.
 */
class KeystoreSealer(private val alias: String = "partage-emule-identite") : SecretSealer {
    private fun existingKey(): SecretKey? = KeyStore.getInstance(STORE).apply { load(null) }.getKey(alias, null) as? SecretKey

    /** One creation at a time: a second key would replace the first, and what it had sealed could not be opened any more. */
    private fun key(): SecretKey = existingKey() ?: synchronized(CREATION) { existingKey() ?: newKey() }

    private fun newKey(): SecretKey {
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, STORE)
        gen.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return gen.generateKey()
    }

    override fun seal(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key()) }
        return c.iv + c.doFinal(plain)
    }

    override fun open(sealed: ByteArray): ByteArray {
        require(sealed.size > IV + 16) { "Données scellées trop courtes" }
        // never a new key here: it could not open anything, and would replace the one that can
        val key = checkNotNull(existingKey()) { "Clé absente du Keystore" }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, sealed, 0, IV))
        return c.doFinal(sealed, IV, sealed.size - IV)
    }

    private companion object {
        val CREATION = Any()
        const val STORE = "AndroidKeyStore"
        const val TRANSFORM = "AES/GCM/NoPadding"
        const val IV = 12
    }
}
