package com.firefly.mesh

import com.firefly.mesh.qr.ContactQrCodec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.MessageDigest

class ContactQrCodecTest {

    private fun fakeDeriveDeviceId(signPk: ByteArray, boxPk: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        md.update(signPk)
        md.update(boxPk)
        return md.digest().take(16).joinToString("") { "%02x".format(it) }
    }

    @Test
    fun roundTripWithUnicodeDisplayName() {
        val signPk = ByteArray(32) { (it + 1).toByte() }
        val boxPk = ByteArray(32) { (it + 40).toByte() }
        val deviceId = fakeDeriveDeviceId(signPk, boxPk)
        val uri = ContactQrCodec.encode(deviceId, "Alice — Camp 🔥", signPk, boxPk)

        val parsed = ContactQrCodec.decode(uri, ::fakeDeriveDeviceId)
        assertTrue(parsed.isSuccess)
        val contact = parsed.getOrThrow()
        assertEquals(deviceId, contact.deviceId)
        assertEquals("Alice — Camp 🔥", contact.displayName)
        assertArrayEquals(signPk, contact.signPublicKey)
        assertArrayEquals(boxPk, contact.boxPublicKey)
    }

    @Test
    fun rejectsSpoofedDeviceId() {
        val signPk = ByteArray(32) { 7 }
        val boxPk = ByteArray(32) { 9 }
        val fakeId = "0".repeat(32)
        val uri = ContactQrCodec.encode(fakeId, "Mallory", signPk, boxPk)

        val parsed = ContactQrCodec.decode(uri, ::fakeDeriveDeviceId)
        assertTrue(parsed.isFailure)
    }

    @Test
    fun rejectsMalformedSchemePathAndKeySizes() {
        assertTrue(ContactQrCodec.decode("https://example.com", ::fakeDeriveDeviceId).isFailure)
        assertTrue(ContactQrCodec.decode("firefly://contact/v2?id=abc", ::fakeDeriveDeviceId).isFailure)
        val shortKeyB64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(16) { 1 })
        val fullKeyB64 = java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(ByteArray(32))
        val badKeyUri = "firefly://contact/v1?id=${"a".repeat(32)}&n=Short&sk=$shortKeyB64&bk=$fullKeyB64"
        assertTrue(ContactQrCodec.decode(badKeyUri, ::fakeDeriveDeviceId).isFailure)
    }
}
