package dev.paddock.security

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import dev.paddock.ssh.EcKey
import dev.paddock.ssh.KeyLostException
import java.security.GeneralSecurityException
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec

/** The key this device logs in to computers with. It is made in the device's hardware, and can't be read out of it. */
object PhoneKey {
    private const val STORE = "AndroidKeyStore"
    private const val NAME = "ssh"

    /** The key, or null if there is none or the device can no longer use it. */
    fun load(): EcKey? = runCatching {
        val store = KeyStore.getInstance(STORE).apply { load(null) }
        val private = store.getKey(NAME, null) as? PrivateKey
        val public = store.getCertificate(NAME)?.publicKey as? ECPublicKey
        if (private != null && public != null) EcKey(private, public) else null
    }.getOrNull()

    /** The key to pair with, a new one if need be. */
    fun loadOrCreate(): EcKey {
        load()?.let { return it }
        try {
            KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_EC, STORE).run {
                initialize(
                    KeyGenParameterSpec.Builder(NAME, KeyProperties.PURPOSE_SIGN)
                        .setAlgorithmParameterSpec(ECGenParameterSpec("secp256r1"))
                        .setDigests(KeyProperties.DIGEST_SHA256)
                        .build(),
                )
                generateKeyPair()
            }
        } catch (e: GeneralSecurityException) {
            throw KeyLostException(e)
        }
        return load() ?: throw KeyLostException()
    }
}
