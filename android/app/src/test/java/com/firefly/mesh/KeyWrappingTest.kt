package com.firefly.mesh

import com.firefly.mesh.security.KeyWrappingProvider
import com.firefly.mesh.security.WrappedSecret
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal class InMemoryAesGcmKeyWrapper : KeyWrappingProvider {
    private var key: SecretKey? = generateKey()
    private val rng = SecureRandom()

    private fun generateKey(): SecretKey {
        val kg = KeyGenerator.getInstance("AES")
        kg.init(256)
        return kg.generateKey()
    }

    private fun requireKey(): SecretKey {
        if (key == null) key = generateKey()
        return key!!
    }

    override fun wrap(plaintext: ByteArray): WrappedSecret {
        val iv = ByteArray(12).also { rng.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, requireKey(), GCMParameterSpec(128, iv))
        val ciphertext = cipher.doFinal(plaintext)
        return WrappedSecret(ciphertext = ciphertext, iv = iv)
    }

    override fun unwrap(wrapped: WrappedSecret): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, requireKey(), GCMParameterSpec(128, wrapped.iv))
        return cipher.doFinal(wrapped.ciphertext)
    }

    override fun deleteKey() {
        key = null
    }
}

class KeyWrappingTest {

    @Test
    fun wrapUnwrapRoundTripUsesDistinctIvsAndRejectsTampering() {
        val wrapper = InMemoryAesGcmKeyWrapper()
        val secret = ByteArray(64) { (it * 3 + 5).toByte() }

        val w1 = wrapper.wrap(secret)
        val w2 = wrapper.wrap(secret)
        assertFalse(w1.iv.contentEquals(w2.iv))
        assertFalse(w1.ciphertext.contentEquals(secret))
        assertArrayEquals(secret, wrapper.unwrap(w1))
        assertArrayEquals(secret, wrapper.unwrap(w2))

        val tampered = w1.ciphertext.clone()
        tampered[0] = (tampered[0].toInt() xor 0xFF).toByte()
        var threw = false
        try {
            wrapper.unwrap(WrappedSecret(tampered, w1.iv))
        } catch (_: AEADBadTagException) {
            threw = true
        }
        assertTrue(threw)
    }
}
