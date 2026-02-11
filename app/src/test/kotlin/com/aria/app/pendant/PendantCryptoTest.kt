package com.aria.app.pendant

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import io.mockk.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Unit tests for PendantCrypto.
 * Tests key generation, storage, and decryption functionality.
 * 
 * Uses mocked SodiumOperations to avoid loading native libraries in unit tests.
 */
class PendantCryptoTest {

    private lateinit var mockContext: Context
    private lateinit var mockPrefs: SharedPreferences
    private lateinit var mockEditor: SharedPreferences.Editor
    private lateinit var mockSodiumOps: SodiumOperations
    private val storedValues = mutableMapOf<String, String?>()

    @Before
    fun setup() {
        // Mock Android Log since it's not available in unit tests
        mockkStatic(Log::class)
        every { Log.d(any(), any()) } returns 0
        every { Log.e(any(), any()) } returns 0
        every { Log.e(any(), any(), any()) } returns 0
        every { Log.w(any(), any<String>()) } returns 0
        every { Log.i(any(), any()) } returns 0

        // Mock Android Base64 since it's not available in unit tests
        mockkStatic(Base64::class)
        every { Base64.encodeToString(any(), any()) } answers {
            java.util.Base64.getEncoder().encodeToString(firstArg())
        }
        every { Base64.decode(any<String>(), any()) } answers {
            java.util.Base64.getDecoder().decode(firstArg<String>())
        }

        // Setup SharedPreferences mock
        mockEditor = mockk(relaxed = true)
        mockPrefs = mockk(relaxed = true)
        mockContext = mockk(relaxed = true)
        mockSodiumOps = mockk(relaxed = true)

        every { mockContext.getSharedPreferences("pendant_crypto", Context.MODE_PRIVATE) } returns mockPrefs
        every { mockPrefs.edit() } returns mockEditor

        // Track stored values
        every { mockEditor.putString(any(), any()) } answers {
            storedValues[firstArg()] = secondArg()
            mockEditor
        }
        every { mockEditor.remove(any()) } answers {
            storedValues.remove(firstArg<String>())
            mockEditor
        }
        every { mockPrefs.getString(any(), any()) } answers {
            storedValues[firstArg()] ?: secondArg()
        }
        every { mockPrefs.contains(any()) } answers {
            storedValues.containsKey(firstArg())
        }

        // Default sodium mock behavior - successful keypair generation
        every { mockSodiumOps.cryptoBoxKeypair(any(), any()) } answers {
            val publicKey = firstArg<ByteArray>()
            val privateKey = secondArg<ByteArray>()
            // Fill with deterministic test data
            for (i in publicKey.indices) publicKey[i] = (i + 1).toByte()
            for (i in privateKey.indices) privateKey[i] = (i + 100).toByte()
            true
        }
    }

    @After
    fun teardown() {
        unmockkAll()
        storedValues.clear()
    }

    private fun createCrypto(): PendantCrypto {
        return PendantCrypto(mockContext, mockSodiumOps, mockPrefs)
    }

    // ========================================================================
    // Key Generation Tests
    // ========================================================================

    @Test
    fun `generateKeyPair creates valid 32-byte public key`() {
        val crypto = createCrypto()

        val publicKey = crypto.generateKeyPair()

        assertEquals("Public key should be 32 bytes", 32, publicKey.size)
    }

    @Test
    fun `generateKeyPair stores keys in preferences`() {
        val crypto = createCrypto()

        crypto.generateKeyPair()

        assertTrue("Private key should be stored", storedValues.containsKey("private_key"))
        assertTrue("Public key should be stored", storedValues.containsKey("public_key"))
    }

    @Test
    fun `generateKeyPair returns different keys each time when sodium generates unique keys`() {
        // Setup sodium to return different keys each call
        var callCount = 0
        every { mockSodiumOps.cryptoBoxKeypair(any(), any()) } answers {
            callCount++
            val publicKey = firstArg<ByteArray>()
            val privateKey = secondArg<ByteArray>()
            for (i in publicKey.indices) publicKey[i] = (i + callCount).toByte()
            for (i in privateKey.indices) privateKey[i] = (i + 100 + callCount).toByte()
            true
        }

        val crypto = createCrypto()
        val key1 = crypto.generateKeyPair()
        storedValues.clear() // Clear to simulate fresh state
        val key2 = crypto.generateKeyPair()

        assertFalse("Generated keys should be unique", key1.contentEquals(key2))
    }

    @Test
    fun `generateKeyPair throws when sodium fails`() {
        every { mockSodiumOps.cryptoBoxKeypair(any(), any()) } returns false
        val crypto = createCrypto()

        assertThrows(IllegalStateException::class.java) {
            crypto.generateKeyPair()
        }
    }

    @Test
    fun `generateKeyPair calls sodium cryptoBoxKeypair`() {
        val crypto = createCrypto()

        crypto.generateKeyPair()

        verify { mockSodiumOps.cryptoBoxKeypair(any(), any()) }
    }

    // ========================================================================
    // hasKeyPair Tests
    // ========================================================================

    @Test
    fun `hasKeyPair returns false initially`() {
        val crypto = createCrypto()

        assertFalse("Should return false when no keys exist", crypto.hasKeyPair())
    }

    @Test
    fun `hasKeyPair returns true after key generation`() {
        val crypto = createCrypto()

        crypto.generateKeyPair()

        assertTrue("Should return true after key generation", crypto.hasKeyPair())
    }

    @Test
    fun `hasKeyPair returns false if only public key exists`() {
        val crypto = createCrypto()
        storedValues["public_key"] = "some_key"

        assertFalse("Should return false if private key is missing", crypto.hasKeyPair())
    }

    @Test
    fun `hasKeyPair returns false if only private key exists`() {
        val crypto = createCrypto()
        storedValues["private_key"] = "some_key"

        assertFalse("Should return false if public key is missing", crypto.hasKeyPair())
    }

    @Test
    fun `hasKeyPair returns true when both keys exist`() {
        val crypto = createCrypto()
        storedValues["public_key"] = "some_public_key"
        storedValues["private_key"] = "some_private_key"

        assertTrue("Should return true when both keys exist", crypto.hasKeyPair())
    }

    // ========================================================================
    // getPublicKey Tests
    // ========================================================================

    @Test
    fun `getPublicKey returns null before generation`() {
        val crypto = createCrypto()

        assertNull("Should return null when no key exists", crypto.getPublicKey())
    }

    @Test
    fun `getPublicKey returns valid key after generation`() {
        val crypto = createCrypto()
        val generatedKey = crypto.generateKeyPair()

        val retrievedKey = crypto.getPublicKey()

        assertNotNull("Should return non-null key after generation", retrievedKey)
        assertArrayEquals("Retrieved key should match generated key", generatedKey, retrievedKey)
    }

    @Test
    fun `getPublicKey returns 32-byte key`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        val publicKey = crypto.getPublicKey()

        assertNotNull(publicKey)
        assertEquals("Public key should be 32 bytes", 32, publicKey!!.size)
    }

    @Test
    fun `getPublicKey returns null for invalid base64`() {
        val crypto = createCrypto()
        storedValues["public_key"] = "invalid!base64!"

        // Mock Base64.decode to throw for invalid input
        every { Base64.decode("invalid!base64!", any()) } throws IllegalArgumentException("Bad base64")

        assertNull("Should return null for invalid base64", crypto.getPublicKey())
    }

    // ========================================================================
    // clearKeys Tests
    // ========================================================================

    @Test
    fun `clearKeys removes stored keys`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()
        assertTrue("Keys should exist before clear", crypto.hasKeyPair())

        crypto.clearKeys()

        assertFalse("Keys should be removed after clear", crypto.hasKeyPair())
    }

    @Test
    fun `clearKeys makes getPublicKey return null`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()
        assertNotNull("Public key should exist before clear", crypto.getPublicKey())

        crypto.clearKeys()

        assertNull("Public key should be null after clear", crypto.getPublicKey())
    }

    @Test
    fun `clearKeys can be called when no keys exist`() {
        val crypto = createCrypto()

        // Should not throw
        crypto.clearKeys()

        assertFalse(crypto.hasKeyPair())
    }

    @Test
    fun `clearKeys calls editor remove for both keys`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        crypto.clearKeys()

        verify { mockEditor.remove("private_key") }
        verify { mockEditor.remove("public_key") }
    }

    // ========================================================================
    // Decryption Tests
    // ========================================================================

    @Test
    fun `decryptAudio returns null when no keys exist`() {
        val crypto = createCrypto()
        val nonce = ByteArray(24)
        val ciphertext = ByteArray(32)
        val tag = ByteArray(16)

        val result = crypto.decryptAudio(nonce, ciphertext, tag)

        assertNull("Should return null when no keys available", result)
    }

    @Test
    fun `decryptAudio returns null for invalid ciphertext`() {
        every { mockSodiumOps.cryptoBoxOpenEasy(any(), any(), any(), any(), any(), any()) } returns false

        val crypto = createCrypto()
        crypto.generateKeyPair()

        val nonce = ByteArray(24) { 0x01 }
        val ciphertext = ByteArray(32) { 0x02 }
        val tag = ByteArray(16) { 0x03 }

        val result = crypto.decryptAudio(nonce, ciphertext, tag)

        // Invalid ciphertext should fail decryption
        assertNull("Should return null for invalid ciphertext", result)
    }

    @Test
    fun `decryptAudio succeeds with valid data`() {
        val expectedPlaintext = "Hello, World!".toByteArray()
        
        every { mockSodiumOps.cryptoBoxOpenEasy(any(), any(), any(), any(), any(), any()) } answers {
            val plaintextBuffer = firstArg<ByteArray>()
            System.arraycopy(expectedPlaintext, 0, plaintextBuffer, 0, 
                minOf(expectedPlaintext.size, plaintextBuffer.size))
            true
        }

        val crypto = createCrypto()
        crypto.generateKeyPair()

        val nonce = ByteArray(24) { 0x01 }
        val ciphertext = ByteArray(expectedPlaintext.size) { 0x02 }
        val tag = ByteArray(16) { 0x03 }

        val result = crypto.decryptAudio(nonce, ciphertext, tag)

        assertNotNull("Should return decrypted data", result)
        assertEquals("Should return correct plaintext size", expectedPlaintext.size, result?.size)
    }

    @Test
    fun `decryptAudio handles empty inputs gracefully`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        val emptyNonce = ByteArray(0)
        val emptyCiphertext = ByteArray(0)
        val emptyTag = ByteArray(0)

        val result = crypto.decryptAudio(emptyNonce, emptyCiphertext, emptyTag)
        assertNull("Should handle empty inputs gracefully", result)
    }

    @Test
    fun `decryptAudio handles wrong nonce size`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        val wrongSizeNonce = ByteArray(12) { 0x01 } // Should be 24 for XChaCha20
        val ciphertext = ByteArray(32) { 0x02 }
        val tag = ByteArray(16) { 0x03 }

        val result = crypto.decryptAudio(wrongSizeNonce, ciphertext, tag)
        assertNull("Should return null for wrong nonce size", result)
    }

    @Test
    fun `decryptAudio handles wrong tag size`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        val nonce = ByteArray(24) { 0x01 }
        val ciphertext = ByteArray(32) { 0x02 }
        val wrongSizeTag = ByteArray(8) { 0x03 } // Should be 16 for Poly1305

        val result = crypto.decryptAudio(nonce, ciphertext, wrongSizeTag)
        assertNull("Should return null for wrong tag size", result)
    }

    @Test
    fun `decryptAudio combines tag and ciphertext correctly`() {
        val capturedCiphertext = slot<ByteArray>()
        every { 
            mockSodiumOps.cryptoBoxOpenEasy(any(), capture(capturedCiphertext), any(), any(), any(), any()) 
        } returns false

        val crypto = createCrypto()
        crypto.generateKeyPair()

        val nonce = ByteArray(24) { 0x01 }
        val ciphertext = ByteArray(10) { 0x02 }
        val tag = ByteArray(16) { 0x03 }

        crypto.decryptAudio(nonce, ciphertext, tag)

        // Verify the combined ciphertext is tag + ciphertext = 26 bytes
        assertEquals("Combined should be tag + ciphertext", 26, capturedCiphertext.captured.size)
    }

    // ========================================================================
    // SealedBox Decryption Tests
    // ========================================================================

    @Test
    fun `decryptSealedBox returns null when no keys exist`() {
        val crypto = createCrypto()
        val sealedData = ByteArray(100)

        val result = crypto.decryptSealedBox(sealedData)

        assertNull("Should return null when no keys available", result)
    }

    @Test
    fun `decryptSealedBox returns null for data smaller than overhead`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        val tooSmall = ByteArray(47) // Minimum is 48 (overhead)

        val result = crypto.decryptSealedBox(tooSmall)

        assertNull("Should return null for data smaller than overhead", result)
    }

    @Test
    fun `decryptSealedBox succeeds with valid sealed data`() {
        val expectedPlaintext = "Sealed content".toByteArray()
        
        every { mockSodiumOps.cryptoBoxSealOpen(any(), any(), any(), any(), any()) } answers {
            val plaintextBuffer = firstArg<ByteArray>()
            System.arraycopy(expectedPlaintext, 0, plaintextBuffer, 0,
                minOf(expectedPlaintext.size, plaintextBuffer.size))
            true
        }

        val crypto = createCrypto()
        crypto.generateKeyPair()

        // Sealed data = overhead (48) + plaintext
        val sealedData = ByteArray(48 + expectedPlaintext.size)

        val result = crypto.decryptSealedBox(sealedData)

        assertNotNull("Should return decrypted data", result)
        assertEquals("Plaintext size should be sealedData - overhead", 
            expectedPlaintext.size, result?.size)
    }

    @Test
    fun `decryptSealedBox returns null when decryption fails`() {
        every { mockSodiumOps.cryptoBoxSealOpen(any(), any(), any(), any(), any()) } returns false

        val crypto = createCrypto()
        crypto.generateKeyPair()

        val sealedData = ByteArray(100)

        val result = crypto.decryptSealedBox(sealedData)

        assertNull("Should return null when decryption fails", result)
    }

    // ========================================================================
    // Key Size Constants Tests
    // ========================================================================

    @Test
    fun `PUBLIC_KEY_SIZE constant is 32`() {
        assertEquals(32, PendantCrypto.PUBLIC_KEY_SIZE)
    }

    @Test
    fun `PRIVATE_KEY_SIZE constant is 32`() {
        assertEquals(32, PendantCrypto.PRIVATE_KEY_SIZE)
    }

    // ========================================================================
    // getPublicKeyBase64 Tests
    // ========================================================================

    @Test
    fun `getPublicKeyBase64 returns null before generation`() {
        val crypto = createCrypto()

        assertNull("Should return null when no key exists", crypto.getPublicKeyBase64())
    }

    @Test
    fun `getPublicKeyBase64 returns base64 string after generation`() {
        val crypto = createCrypto()
        crypto.generateKeyPair()

        val base64Key = crypto.getPublicKeyBase64()

        assertNotNull("Should return base64 string after generation", base64Key)
        assertTrue("Should be valid base64", base64Key!!.isNotEmpty())
    }
}
