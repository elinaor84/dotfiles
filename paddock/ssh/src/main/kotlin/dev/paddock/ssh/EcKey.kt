package dev.paddock.ssh

import com.jcraft.jsch.Identity
import java.io.ByteArrayOutputStream
import java.math.BigInteger
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.PrivateKey
import java.security.Signature
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPrivateKeySpec
import java.util.Base64

/** A P-256 key to log in with. [private] may be a handle to a key the device's hardware keeps to itself. */
class EcKey private constructor(private val private: PrivateKey, private val point: ByteArray) {
    constructor(private: PrivateKey, public: ECPublicKey) :
        this(private, byteArrayOf(UNCOMPRESSED) + fixed(public.w.affineX) + fixed(public.w.affineY))

    private val blob = packed(ALGORITHM.encodeToByteArray(), CURVE.encodeToByteArray(), point)

    /** The key as `authorized_keys` writes it. */
    val publicLine: String get() = "$ALGORITHM ${Base64.getEncoder().encodeToString(blob)}"

    fun sign(data: ByteArray): ByteArray {
        val der = Signature.getInstance("SHA256withECDSA").run {
            initSign(private)
            update(data)
            sign()
        }
        return packed(ALGORITHM.encodeToByteArray(), rawSignature(der))
    }

    internal fun identity(): Identity = object : Identity {
        override fun setPassphrase(passphrase: ByteArray?) = true
        override fun getPublicKeyBlob() = blob
        override fun getSignature(data: ByteArray) = sign(data)
        override fun getSignature(data: ByteArray, alg: String?) = sign(data)
        override fun getAlgName() = ALGORITHM
        override fun getName() = "paddock"
        override fun isEncrypted() = false
        override fun clear() = Unit
    }

    companion object {
        const val ALGORITHM = "ecdsa-sha2-nistp256"
        private const val CURVE = "nistp256"
        private const val UNCOMPRESSED: Byte = 4
        private const val SIZE = 32

        /** Reads a key from its 32 secret bytes followed by its 65 public ones. */
        fun fromBytes(bytes: ByteArray): EcKey {
            require(bytes.size == SIZE + 1 + 2 * SIZE && bytes[SIZE] == UNCOMPRESSED)
            val curve = AlgorithmParameters.getInstance("EC").apply { init(ECGenParameterSpec("secp256r1")) }.getParameterSpec(ECParameterSpec::class.java)
            val private = KeyFactory.getInstance("EC").generatePrivate(ECPrivateKeySpec(BigInteger(1, bytes.copyOf(SIZE)), curve))
            return EcKey(private, bytes.copyOfRange(SIZE, bytes.size))
        }

        private fun fixed(number: BigInteger): ByteArray {
            val bytes = number.toByteArray()
            return ByteArray(SIZE).also { out ->
                val used = minOf(bytes.size, SIZE)
                bytes.copyInto(out, SIZE - used, bytes.size - used)
            }
        }

        /** Java signs in ASN.1, `SEQUENCE { INTEGER r, INTEGER s }`. SSH wants the two numbers in its own form. */
        internal fun rawSignature(der: ByteArray): ByteArray {
            val input = ByteBuffer.wrap(der)
            fun next(tag: Int): Int {
                require(input.get().toInt() == tag)
                return input.get().toInt().also { require(it in 0..127) }
            }
            next(0x30)
            val r = ByteArray(next(0x02)).also(input::get)
            val s = ByteArray(next(0x02)).also(input::get)
            return packed(r, s)
        }

        /** Each part after its length, as SSH packs strings and numbers. */
        internal fun packed(vararg parts: ByteArray): ByteArray = ByteArrayOutputStream().apply {
            for (part in parts) {
                write(ByteBuffer.allocate(4).putInt(part.size).array())
                write(part)
            }
        }.toByteArray()
    }
}
