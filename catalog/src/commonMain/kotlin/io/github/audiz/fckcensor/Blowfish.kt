@file:OptIn(kotlin.ExperimentalUnsignedTypes::class)

package io.github.audiz.fckcensor

import kotlin.math.abs
import kotlin.math.sin

/**
 * Blowfish (Schneier, 1993) на чистом Kotlin — нужен для расшифровки
 * потоков Deezer (формат BF_CBC_STRIPE). Реализация эталонная:
 * 16 раундов сети Фейстеля, ключевое расписание 1042 слова,
 * таблицы — hex-цифры π (см. [BlowfishTables]).
 *
 * Для потоков Deezer применяется не сплошной CBC, а «полосатый»:
 * каждый ТРЕТИЙ 2048-байтный блок (индексы 0, 3, 6, ...) зашифрован
 * Blowfish-CBC с фиксированным IV, остальные блоки идут в открытом виде.
 * Частичный хвостовой блок не шифруется никогда.
 */
internal class Blowfish(key: ByteArray) {

    private val p = UIntArray(18)
    private val s = Array(4) { UIntArray(256) }

    init {
        require(key.isNotEmpty() && key.size <= 56) { "Blowfish key must be 1..56 bytes" }
        // P ^= ключ (циклически, по 32 бита big-endian)
        var ki = 0
        for (i in 0 until 18) {
            var w = 0u
            repeat(4) {
                w = (w shl 8) or (key[ki].toUInt() and 0xFFu)
                ki = (ki + 1) % key.size
            }
            p[i] = BlowfishTables.P_INIT[i] xor w
        }
        for (b in 0 until 4) {
            for (j in 0 until 256) s[b][j] = BlowfishTables.S_INIT[b][j]
        }
        // Ключевое расписание: шифруем нулевой блок и подставляем в P, затем в S
        var l = 0u
        var r = 0u
        var i = 0
        while (i < 18) {
            val (nl, nr) = encryptBlock(l, r)
            p[i] = nl; p[i + 1] = nr
            l = nl; r = nr
            i += 2
        }
        for (b in 0 until 4) {
            var j = 0
            while (j < 256) {
                val (nl, nr) = encryptBlock(l, r)
                s[b][j] = nl; s[b][j + 1] = nr
                l = nl; r = nr
                j += 2
            }
        }
    }

    private fun f(x: UInt): UInt {
        val a = (x shr 24).toInt() and 0xFF
        val b = (x shr 16).toInt() and 0xFF
        val c = (x shr 8).toInt() and 0xFF
        val d = x.toInt() and 0xFF
        return ((s[0][a] + s[1][b]) xor s[2][c]) + s[3][d]
    }

    fun encryptBlock(lIn: UInt, rIn: UInt): Pair<UInt, UInt> {
        var l = lIn
        var r = rIn
        for (i in 0 until 16) {
            l = l xor p[i]
            r = r xor f(l)
            val t = l; l = r; r = t
        }
        val t = l; l = r; r = t
        r = r xor p[16]
        l = l xor p[17]
        return l to r
    }

    fun decryptBlock(lIn: UInt, rIn: UInt): Pair<UInt, UInt> {
        var l = lIn
        var r = rIn
        for (i in 17 downTo 2) {
            l = l xor p[i]
            r = r xor f(l)
            val t = l; l = r; r = t
        }
        val t = l; l = r; r = t
        r = r xor p[1]
        l = l xor p[0]
        return l to r
    }
}

/** MD5 на чистом Kotlin (RFC 1321) — для ключей/URL Deezer. */
internal object Md5 {

    private val S = intArrayOf(
        7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22, 7, 12, 17, 22,
        5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20, 5, 9, 14, 20,
        4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23, 4, 11, 16, 23,
        6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21, 6, 10, 15, 21,
    )

    // K[i] = floor(abs(sin(i+1)) * 2^32) — считаем на месте, таблица не нужна
    private val K = UIntArray(64) { i ->
        (abs(sin((i + 1).toDouble())) * 4294967296.0).toUInt()
    }

    fun digest(msg: ByteArray): ByteArray {
        var a0 = 0x67452301u
        var b0 = 0xEFCDAB89u
        var c0 = 0x98BADCFEu
        var d0 = 0x10325476u

        // Паддинг: 0x80, нули до ≡56 (mod 64), длина в битах (8 байт LE)
        val bitLen = msg.size.toLong() * 8L
        val padLen = ((56 - (msg.size + 1) % 64) + 64) % 64
        val full = ByteArray(msg.size + 1 + padLen + 8)
        msg.copyInto(full)
        full[msg.size] = 0x80.toByte()
        for (i in 0 until 8) full[full.size - 8 + i] = (bitLen shr (8 * i)).toByte()

        val m = UIntArray(16)
        var off = 0
        while (off < full.size) {
            for (i in 0 until 16) {
                val j = off + i * 4
                m[i] = (full[j].toUInt() and 0xFFu) or
                    ((full[j + 1].toUInt() and 0xFFu) shl 8) or
                    ((full[j + 2].toUInt() and 0xFFu) shl 16) or
                    ((full[j + 3].toUInt() and 0xFFu) shl 24)
            }
            var a = a0; var b = b0; var c = c0; var d = d0
            for (i in 0 until 64) {
                var f: UInt
                val g: Int
                when (i / 16) {
                    0 -> { f = (b and c) or (b.inv() and d); g = i }
                    1 -> { f = (d and b) or (d.inv() and c); g = (5 * i + 1) % 16 }
                    2 -> { f = b xor c xor d; g = (3 * i + 5) % 16 }
                    else -> { f = c xor (b or d.inv()); g = (7 * i) % 16 }
                }
                val tmp = d
                d = c
                c = b
                val sum = a + f + K[i] + m[g]
                b = b + (sum shl S[i] or (sum shr (32 - S[i])))
                a = tmp
            }
            a0 += a; b0 += b; c0 += c; d0 += d
            off += 64
        }

        val out = ByteArray(16)
        val words = uintArrayOf(a0, b0, c0, d0)
        for (w in 0 until 4) {
            for (i in 0 until 4) out[w * 4 + i] = (words[w] shr (8 * i)).toByte()
        }
        return out
    }

    fun hex(msg: ByteArray): String {
        val d = digest(msg)
        val sb = StringBuilder(32)
        for (b in d) sb.append((b.toInt() and 0xFF).toString(16).padStart(2, '0'))
        return sb.toString()
    }
}

/**
 * Крипто-хелперы Deezer: вывод ключа трека и «полосатая» CBC-дешифровка.
 * Публичный объект: дешифровка вызывается из shared-слоя (потоковый
 * MediaDataSource), детали Blowfish/MD5 остаются internal.
 */
object DzCrypto {

    /** Фиксированный IV формата BF_CBC_STRIPE. */
    private val DZ_IV = byteArrayOf(0, 1, 2, 3, 4, 5, 6, 7)

    /** Размер «полосы» Deezer: каждая третья зашифрована. */
    const val STRIPE = 2048

    /**
     * Ключ Blowfish для трека: md5(id) как hex-строка, XOR половин
     * с секретом приложения Deezer (публично известная константа клиента).
     */
    fun trackKey(sngId: Long): ByteArray {
        val h = Md5.hex(sngId.toString().encodeToByteArray()).encodeToByteArray()
        val secret = "g4el58wc0zvf9na1".encodeToByteArray()
        return ByteArray(16) { i -> (h[i].toInt() xor h[i + 16].toInt() xor secret[i].toInt()).toByte() }
    }

    /**
     * Классический URL CDN Deezer (фолбэк, если v1/get_url недоступен):
     * md5(md5Origin¤format¤sngId¤mediaVersion), хост по первой букве md5Origin.
     */
    fun classicUrl(md5Origin: String, formatNum: Int, sngId: Long, mediaVersion: String): String {
        val data = "$md5Origin¤$formatNum¤$sngId¤$mediaVersion".encodeToByteArray()
        return "https://cdns-proxy-${md5Origin.first()}.dzcdn.net/mobile/1/${Md5.hex(data)}"
    }

    /**
     * Расшифровать диапазон потока Deezer, скачанный с абсолютного смещения
     * [absoluteStart]. Полные 2048-байтные страйпы с индексом %3==0
     * дешифруются Blowfish-CBC (IV фиксированный, цепочка внутри страйпа);
     * остальное остаётся как есть. Частичные страйпы по краям диапазона
     * не трогаем — наши range-запросы выровнены по 256 КБ, так что
     * страйпы всегда попадают целиком.
     */
    fun decryptChunk(enc: ByteArray, key: ByteArray, absoluteStart: Long): ByteArray {
        if (enc.isEmpty()) return enc
        val cipher = Blowfish(key)
        val out = enc.copyOf()
        var stripeStart = ((absoluteStart + STRIPE - 1) / STRIPE) * STRIPE
        val rangeEnd = absoluteStart + enc.size
        while (stripeStart + STRIPE <= rangeEnd) {
            val stripeIndex = stripeStart / STRIPE
            if (stripeIndex % 3 == 0L) {
                val off = (stripeStart - absoluteStart).toInt()
                cbcDecryptInPlace(cipher, out, off, STRIPE)
            }
            stripeStart += STRIPE
        }
        return out
    }

    /** Blowfish-CBC расшифровка len байт на месте (len кратен 8), IV = DZ_IV. */
    private fun cbcDecryptInPlace(cipher: Blowfish, buf: ByteArray, offset: Int, len: Int) {
        var prevL = readBe32(DZ_IV, 0)
        var prevR = readBe32(DZ_IV, 4)
        var i = offset
        val end = offset + len
        while (i < end) {
            val cl = readBe32(buf, i)
            val cr = readBe32(buf, i + 4)
            val (pl, pr) = cipher.decryptBlock(cl, cr)
            writeBe32(buf, i, pl xor prevL)
            writeBe32(buf, i + 4, pr xor prevR)
            prevL = cl; prevR = cr
            i += 8
        }
    }

    private fun readBe32(b: ByteArray, off: Int): UInt =
        ((b[off].toUInt() and 0xFFu) shl 24) or
            ((b[off + 1].toUInt() and 0xFFu) shl 16) or
            ((b[off + 2].toUInt() and 0xFFu) shl 8) or
            (b[off + 3].toUInt() and 0xFFu)

    private fun writeBe32(b: ByteArray, off: Int, v: UInt) {
        b[off] = (v shr 24).toByte()
        b[off + 1] = (v shr 16).toByte()
        b[off + 2] = (v shr 8).toByte()
        b[off + 3] = v.toByte()
    }
}
