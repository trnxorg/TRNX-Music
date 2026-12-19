package io.github.audiz.fckcensor

import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals

class DeezerCryptoTest {
    private val key = "0123456789abcdef".encodeToByteArray()
    private val iv = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)

    private fun encryptStripe(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("Blowfish/CBC/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "Blowfish"), IvParameterSpec(iv))
        return cipher.doFinal(plain)
    }

    private fun encryptedFixture(plain: ByteArray): ByteArray {
        val out = plain.copyOf()
        var offset = 0
        var stripeIndex = 0L
        while (offset + DzCrypto.STRIPE <= plain.size) {
            if (stripeIndex % 3L == 0L) {
                val encrypted = encryptStripe(plain.copyOfRange(offset, offset + DzCrypto.STRIPE))
                encrypted.copyInto(out, offset)
            }
            offset += DzCrypto.STRIPE
            stripeIndex++
        }
        return out
    }

    @Test
    fun jceKnownAnswerWholeFileAndAlignedRangesMatch() {
        val plain = ByteArray(DzCrypto.STRIPE * 9 + 777)
        SecureRandom(byteArrayOf(7, 3, 1)).nextBytes(plain)
        val encrypted = encryptedFixture(plain)

        val whole = DzCrypto.decryptChunk(encrypted, key, 0L)
        assertContentEquals(plain, whole)

        val chunkSize = 256 * 1024
        var start = 0
        while (start < encrypted.size) {
            val end = minOf(start + chunkSize, encrypted.size)
            val range = encrypted.copyOfRange(start, end)
            val decrypted = DzCrypto.decryptChunk(range, key, start.toLong())
            assertContentEquals(
                plain.copyOfRange(start, end),
                decrypted,
                "Диапазон $start..<$end отличается от расшифровки целого файла",
            )
            start = end
        }
    }

    @Test
    fun nonZeroAlignedOffsetAndUnencryptedStripesAreHandled() {
        val plain = ByteArray(DzCrypto.STRIPE * 7) { index -> (index * 31 + 11).toByte() }
        val encrypted = encryptedFixture(plain)
        val start = DzCrypto.STRIPE * 3

        val decrypted = DzCrypto.decryptChunk(encrypted.copyOfRange(start, encrypted.size), key, start.toLong())
        assertContentEquals(plain.copyOfRange(start, plain.size), decrypted)

        // Страйпы 1 и 2 не зашифрованы и обязаны остаться байт-в-байт.
        assertContentEquals(
            plain.copyOfRange(DzCrypto.STRIPE, DzCrypto.STRIPE * 3),
            encrypted.copyOfRange(DzCrypto.STRIPE, DzCrypto.STRIPE * 3),
        )
    }

    @Test
    fun partialTailIsNotTreatedAsEncryptedStripe() {
        val plain = ByteArray(DzCrypto.STRIPE + 113) { it.toByte() }
        val encrypted = encryptedFixture(plain)
        val tail = encrypted.copyOfRange(DzCrypto.STRIPE, encrypted.size)
        assertEquals(113, tail.size)
        assertContentEquals(plain.copyOfRange(DzCrypto.STRIPE, plain.size), tail)
        assertContentEquals(plain, DzCrypto.decryptChunk(encrypted, key, 0L))
    }
}
