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

    override fun seal(plain: ByteArray): ByteArray = GcmBox.seal(key(), plain)

    // never a new key here: it could not open anything, and would replace the one that can
    override fun open(sealed: ByteArray): ByteArray = GcmBox.open(sealed) { checkNotNull(existingKey()) { "Clé absente du Keystore" } }

    private companion object {
        val CREATION = Any()
        const val STORE = "AndroidKeyStore"
    }
}

/** What [KeystoreSealer] writes: the 12-byte IV, the ciphertext, its 16-byte tag. */
internal object GcmBox {
    private const val TRANSFORM = "AES/GCM/NoPadding"
    private const val IV = 12
    private const val TAG = 16

    fun seal(key: SecretKey, plain: ByteArray): ByteArray {
        val c = Cipher.getInstance(TRANSFORM).apply { init(Cipher.ENCRYPT_MODE, key) }
        return c.iv + c.doFinal(plain)
    }

    /** Nothing but the IV and the tag is an empty text, sealed: a list the user emptied, not a cut file. */
    fun open(sealed: ByteArray, key: () -> SecretKey): ByteArray {
        require(sealed.size >= IV + TAG) { "Données scellées trop courtes" }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(8 * TAG, sealed, 0, IV))
        return c.doFinal(sealed, IV, sealed.size - IV)
    }
}
