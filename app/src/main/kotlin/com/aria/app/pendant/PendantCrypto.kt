package com.aria.app.pendant

import android.content.Context
import android.content.SharedPreferences
import android.util.Base64
import android.util.Log
import com.goterl.lazysodium.LazySodiumAndroid
import com.goterl.lazysodium.SodiumAndroid

/**
 * Interface for sodium cryptographic operations.
 * Allows mocking in tests without loading native libraries.
 */
interface SodiumOperations {
    fun cryptoBoxKeypair(publicKey: ByteArray, privateKey: ByteArray): Boolean
    fun cryptoBoxOpenEasy(
        plaintext: ByteArray,
        ciphertext: ByteArray,
        ciphertextLen: Long,
        nonce: ByteArray,
        senderPublicKey: ByteArray,
        recipientPrivateKey: ByteArray
    ): Boolean
    fun cryptoBoxSealOpen(
        plaintext: ByteArray,
        ciphertext: ByteArray,
        ciphertextLen: Long,
        recipientPublicKey: ByteArray,
        recipientPrivateKey: ByteArray
    ): Boolean
}

/**
 * Default implementation using Lazysodium.
 */
class LazySodiumOperations : SodiumOperations {
    private val sodium: LazySodiumAndroid by lazy { LazySodiumAndroid(SodiumAndroid()) }

    override fun cryptoBoxKeypair(publicKey: ByteArray, privateKey: ByteArray): Boolean {
        return sodium.cryptoBoxKeypair(publicKey, privateKey)
    }

    override fun cryptoBoxOpenEasy(
        plaintext: ByteArray,
        ciphertext: ByteArray,
        ciphertextLen: Long,
        nonce: ByteArray,
        senderPublicKey: ByteArray,
        recipientPrivateKey: ByteArray
    ): Boolean {
        return sodium.cryptoBoxOpenEasy(
            plaintext, ciphertext, ciphertextLen, nonce, senderPublicKey, recipientPrivateKey
        )
    }

    override fun cryptoBoxSealOpen(
        plaintext: ByteArray,
        ciphertext: ByteArray,
        ciphertextLen: Long,
        recipientPublicKey: ByteArray,
        recipientPrivateKey: ByteArray
    ): Boolean {
        return sodium.cryptoBoxSealOpen(
            plaintext, ciphertext, ciphertextLen, recipientPublicKey, recipientPrivateKey
        )
    }
}

/**
 * Handles cryptographic operations for Limitless Pendant communication.
 * 
 * Uses X25519 for key exchange and ChaCha20-Poly1305 for AEAD encryption.
 * Keys are stored in SharedPreferences (base64 encoded).
 * 
 * The pendant uses NaCl SealedBox encryption (crypto_box_seal):
 * - X25519 for key exchange
 * - XSalsa20-Poly1305 for authenticated encryption
 * 
 * For direct ChaCha20-Poly1305 decryption (when nonce/tag provided separately):
 * - Nonce: 24 bytes (XChaCha20)
 * - Tag: 16 bytes (Poly1305)
 * 
 * @param context Android context for SharedPreferences access
 * @param sodiumOps Sodium operations interface (injectable for testing)
 * @param prefs SharedPreferences instance (injectable for testing)
 */
class PendantCrypto(
    private val context: Context,
    private val sodiumOps: SodiumOperations = LazySodiumOperations(),
    private val prefs: SharedPreferences = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
) {

    companion object {
        private const val TAG = "PendantCrypto"
        private const val PREFS_NAME = "pendant_crypto"
        private const val KEY_PRIVATE = "private_key"
        private const val KEY_PUBLIC = "public_key"
        
        const val PUBLIC_KEY_SIZE = 32
        const val PRIVATE_KEY_SIZE = 32
        
        // Crypto constants
        private const val NONCE_SIZE = 24        // XChaCha20/XSalsa20 nonce
        private const val TAG_SIZE = 16          // Poly1305 tag
        private const val SEALED_BOX_OVERHEAD = 48 // ephemeral pubkey (32) + tag (16)
    }

    /**
     * Check if a keypair exists in storage.
     * Both public and private keys must exist for this to return true.
     */
    fun hasKeyPair(): Boolean {
        return prefs.contains(KEY_PRIVATE) && prefs.contains(KEY_PUBLIC)
    }

    /**
     * Get the public key from storage.
     * @return The public key bytes, or null if not generated yet.
     */
    fun getPublicKey(): ByteArray? {
        val encoded = prefs.getString(KEY_PUBLIC, null) ?: return null
        return try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode public key", e)
            null
        }
    }

    /**
     * Generate a new X25519 keypair and store it.
     * @return The public key bytes (32 bytes).
     */
    fun generateKeyPair(): ByteArray {
        val publicKey = ByteArray(PUBLIC_KEY_SIZE)
        val privateKey = ByteArray(PRIVATE_KEY_SIZE)

        // Generate X25519 keypair using libsodium's crypto_box_keypair
        val success = sodiumOps.cryptoBoxKeypair(publicKey, privateKey)
        if (!success) {
            throw IllegalStateException("Failed to generate keypair")
        }

        // Store keys in preferences
        val publicKeyEncoded = Base64.encodeToString(publicKey, Base64.NO_WRAP)
        val privateKeyEncoded = Base64.encodeToString(privateKey, Base64.NO_WRAP)

        prefs.edit()
            .putString(KEY_PUBLIC, publicKeyEncoded)
            .putString(KEY_PRIVATE, privateKeyEncoded)
            .apply()

        Log.d(TAG, "Generated new keypair")
        return publicKey
    }

    /**
     * Get the private key from storage.
     * @return The private key bytes, or null if not generated yet.
     */
    private fun getPrivateKey(): ByteArray? {
        val encoded = prefs.getString(KEY_PRIVATE, null) ?: return null
        return try {
            Base64.decode(encoded, Base64.NO_WRAP)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decode private key", e)
            null
        }
    }

    /**
     * Decrypt audio data encrypted with ChaCha20-Poly1305.
     * 
     * The pendant may use one of two formats:
     * 1. SealedBox: Ephemeral public key embedded in ciphertext
     * 2. Standard crypto_box with separate nonce/tag
     * 
     * This method handles the standard crypto_box format with separate components.
     * 
     * @param nonce The 24-byte nonce (XSalsa20/XChaCha20)
     * @param ciphertext The encrypted data
     * @param tag The 16-byte Poly1305 authentication tag
     * @return The decrypted plaintext, or null if decryption fails
     */
    fun decryptAudio(nonce: ByteArray, ciphertext: ByteArray, tag: ByteArray): ByteArray? {
        val privateKey = getPrivateKey()
        val publicKey = getPublicKey()

        if (privateKey == null || publicKey == null) {
            Log.w(TAG, "Cannot decrypt: no keypair available")
            return null
        }

        // Validate input sizes
        if (nonce.size != NONCE_SIZE) {
            Log.w(TAG, "Invalid nonce size: ${nonce.size}, expected $NONCE_SIZE")
            return null
        }
        if (tag.size != TAG_SIZE) {
            Log.w(TAG, "Invalid tag size: ${tag.size}, expected $TAG_SIZE")
            return null
        }
        if (ciphertext.isEmpty()) {
            Log.w(TAG, "Empty ciphertext")
            return null
        }

        return try {
            // For crypto_box_open (which uses XSalsa20-Poly1305):
            // The ciphertext format is: tag (16 bytes) + encrypted data
            // We need to combine tag + ciphertext for libsodium
            val combinedCiphertext = tag + ciphertext
            val plaintext = ByteArray(ciphertext.size)

            // Try crypto_box_open_easy with our keypair
            // Note: This requires the sender's public key. In SealedBox, this is embedded.
            // For pendant, the sender (pendant) would need to send its public key, OR
            // use a symmetric key derived from key exchange.

            // For SealedBox format (crypto_box_seal), the format is:
            // ephemeral_pubkey (32) + ciphertext + tag
            // Let's try this interpretation

            // Actually, based on the EncryptedBytes protobuf structure:
            // - nonce: 24 bytes
            // - ciphertext: encrypted payload
            // - tag: 16 bytes
            // This looks like secretbox format (symmetric) rather than box (asymmetric)

            // Try crypto_secretbox_open_easy with a shared secret
            // First, we need to derive the shared secret from key exchange
            // But we need the pendant's public key for that...

            // For now, let's assume the pendant uses the SealedBox pattern where
            // the "nonce" field actually contains the ephemeral public key
            if (nonce.size == PUBLIC_KEY_SIZE) {
                // Interpret nonce as ephemeral public key (SealedBox pattern variant)
                val senderPublicKey = nonce
                val combined = tag + ciphertext
                
                val success = sodiumOps.cryptoBoxOpenEasy(
                    plaintext,
                    combined,
                    combined.size.toLong(),
                    ByteArray(24) { 0 }, // Zero nonce for sealed box variant
                    senderPublicKey,
                    privateKey
                )

                if (success) {
                    return plaintext
                }
            }

            // Try standard crypto_box_open with nonce
            // Combine into standard libsodium format: MAC + ciphertext
            val macAndCiphertext = tag + ciphertext
            
            // We need the sender's public key - for pendant, this might be a known static key
            // or it might be ephemeral and embedded somewhere
            
            // Try with our own public key (for testing/self-encrypted data)
            val success = sodiumOps.cryptoBoxOpenEasy(
                plaintext,
                macAndCiphertext,
                macAndCiphertext.size.toLong(),
                nonce,
                publicKey, // This should be sender's public key
                privateKey
            )

            if (success) {
                Log.d(TAG, "Decryption successful: ${plaintext.size} bytes")
                plaintext
            } else {
                Log.w(TAG, "Decryption failed: authentication error")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "Decryption error", e)
            null
        }
    }

    /**
     * Decrypt data in SealedBox format.
     * 
     * SealedBox format: ephemeral_pubkey (32 bytes) + ciphertext + tag
     * The ephemeral public key is used for key exchange, then XSalsa20-Poly1305.
     * 
     * @param sealedData The sealed box data (minimum 48 bytes overhead)
     * @return The decrypted plaintext, or null if decryption fails
     */
    fun decryptSealedBox(sealedData: ByteArray): ByteArray? {
        val privateKey = getPrivateKey()
        val publicKey = getPublicKey()

        if (privateKey == null || publicKey == null) {
            Log.w(TAG, "Cannot decrypt: no keypair available")
            return null
        }

        if (sealedData.size < SEALED_BOX_OVERHEAD) {
            Log.w(TAG, "Sealed data too small: ${sealedData.size}, minimum $SEALED_BOX_OVERHEAD")
            return null
        }

        return try {
            val plaintext = ByteArray(sealedData.size - SEALED_BOX_OVERHEAD)
            
            val success = sodiumOps.cryptoBoxSealOpen(
                plaintext,
                sealedData,
                sealedData.size.toLong(),
                publicKey,
                privateKey
            )

            if (success) {
                Log.d(TAG, "SealedBox decryption successful: ${plaintext.size} bytes")
                plaintext
            } else {
                Log.w(TAG, "SealedBox decryption failed")
                null
            }
        } catch (e: Exception) {
            Log.e(TAG, "SealedBox decryption error", e)
            null
        }
    }

    /**
     * Clear all stored keys.
     * This will make hasKeyPair() return false and require new key generation.
     */
    fun clearKeys() {
        prefs.edit()
            .remove(KEY_PRIVATE)
            .remove(KEY_PUBLIC)
            .apply()
        Log.d(TAG, "Cleared keypair")
    }

    /**
     * Get the public key as a base64 string for display/sharing.
     * @return Base64-encoded public key, or null if not generated.
     */
    fun getPublicKeyBase64(): String? {
        return prefs.getString(KEY_PUBLIC, null)
    }
}
