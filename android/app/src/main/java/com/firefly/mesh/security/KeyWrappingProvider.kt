package com.firefly.mesh.security

data class WrappedSecret(
    val ciphertext: ByteArray,
    val iv: ByteArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WrappedSecret) return false
        return ciphertext.contentEquals(other.ciphertext) &&
            iv.contentEquals(other.iv)
    }

    override fun hashCode(): Int {
        var result = ciphertext.contentHashCode()
        result = 31 * result + iv.contentHashCode()
        return result
    }
}

interface KeyWrappingProvider {
    fun wrap(plaintext: ByteArray): WrappedSecret
    fun unwrap(wrapped: WrappedSecret): ByteArray
    fun deleteKey()
}
