package io.github.audiz

import io.github.audiz.util.AudioHeaderParser
import io.github.audiz.fckcensor.YoutubeAudioSource
import io.github.audiz.fckcensor.YoutubeReadFailure
import io.github.audiz.util.AudioTags
import kotlinx.coroutines.CancellationException
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertFalse
import kotlin.test.assertEquals
import java.io.File

class MusicStorageTest {
    @Test
    fun originalDownloadIsByteExactAndNoPartialFileIsPublished() = kotlinx.coroutines.runBlocking {
        val root = kotlin.io.path.createTempDirectory("soundcloud-original").toFile()
        val path = File(root, "Artist — Demo [sc_32].wav")
        val audio = validWavBytes(16000)
        try {
            assertFailsWith<java.io.IOException> {
                publishAudioFile(path.path, audio.size.toLong(), 2000, {}) {
                    it.write(audio, 0, 1000)
                    throw java.io.IOException("disconnect")
                }
            }
            assertTrue(root.listFiles().orEmpty().isEmpty())
            assertFailsWith<CancellationException> {
                publishAudioFile(path.path, audio.size.toLong(), 2000, { throw CancellationException() }) {
                    it.write(audio)
                }
            }
            assertTrue(root.listFiles().orEmpty().isEmpty())
            val file = publishAudioFile(path.path, audio.size.toLong(), 2000, {}) { it.write(audio) }
            assertEquals("WAV", file.format)
            assertTrue(path.readBytes().contentEquals(audio))
            assertFailsWith<IllegalStateException> {
                publishAudioFile(path.path, audio.size.toLong(), 2000, {}) { it.write(audio) }
            }
            assertEquals(1, root.listFiles().orEmpty().size)
            assertTrue(path.readBytes().contentEquals(audio))
        } finally {
            root.deleteRecursively()
        }
    }


    private fun validWavBytes(sampleCount: Int = 8_000): ByteArray {
        fun Int.le(): ByteArray = byteArrayOf(toByte(), (this ushr 8).toByte(), (this ushr 16).toByte(), (this ushr 24).toByte())
        fun Short.le(): ByteArray = byteArrayOf(toByte(), (this.toInt() ushr 8).toByte())
        val header = java.io.ByteArrayOutputStream()
        header.write("RIFF".toByteArray()); header.write((36 + sampleCount).le()); header.write("WAVE".toByteArray())
        header.write("fmt ".toByteArray()); header.write(16.le()); header.write(1.toShort().le())
        header.write(1.toShort().le()); header.write(8_000.le()); header.write(8_000.le())
        header.write(1.toShort().le()); header.write(8.toShort().le())
        header.write("data".toByteArray()); header.write(sampleCount.le())
        return header.toByteArray() + ByteArray(sampleCount) { (it % 200).toByte() }
    }

    private fun decodeFixture(value: String): ByteArray =
        java.util.Base64.getDecoder().decode(value.trimIndent().replace("\n", ""))

    // Односекундные файлы, фактически закодированные FFmpeg (Opus 48 кГц и Vorbis 32 кГц).
    private val realWebMBytes = decodeFixture("""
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
""")

    private val realOpusBytes = decodeFixture("""
T2dnUwACAAAAAAAAAACcCo2YAAAAAHIzRYkBE09wdXNIZWFkAQE4AYC7AAAAAABPZ2dTAAAAAAAAAAAAAJwKjZgBAAAAKt99hwE+
T3B1c1RhZ3MNAAAATGF2ZjU5LjI3LjEwMAEAAAAdAAAAZW5jb2Rlcj1MYXZjNTkuMzcuMTAwIGxpYm9wdXNPZ2dTAACAuwAAAAAA
AJwKjZgCAAAA1pJVYzIoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKCgoKHiCArA17RGuAOVS
zOarECFE/0Kruxyn7W7Di2kXZeYLIwubPZwtAD14qn6fV+MpvJkPhGiT4IpIcBUHeZeY1qhonKQ0BUY5RAlPduGTXEOleJ/5uWVe
3pOkqs09hSCryKzwATnqoRJdzQchkTVc2gkePC4Ub9LAHXioy/ZZJf85AFd99pbSamLlhgTU1VdLsrL3vvAAzV2G0G2R2WkML/J4
o0YxAEtcqoqBon9vXZ0yEl5105aWcYCkHFb1KT04wI/qrrMBwv1FeKD2djtwr9PoqZ84AWwqoi8ND1yAxoAiUTU8dLUOaVSps8xl
iOQQQnicTzUW1BRkg2KYDFAKGY+wD1BqXpMlpdt5/M2hg4Ctn7cW5eQzv4V4nrFZaT60kmDANdsMfns0piqxjuNEPXRvyGvpB6Cx
pXapxX/k62nVeKwxdlkl/zkAV33qqQv04fZKwmbYGsUCt71+3OjEPKFIyhexdxkmO0tBAaXQ4ef/g17yjwmeIgLbw+Edb9wkzDRr
EEJGLKkRttht3OWayABLQQuh96kM389R3okg/nU+AT8rdrrXnF6E7fg/UAAAAAAAAAAAAAAASJ0E9ra46AWVpjPJkSk2QiszWdrO
vJ3EEYK4yIjDdokfDv8cQ2D9wEtBBJzcmaDMq7WeQ/zvOGUUd2c9rQQtIYaoeeDFYXrBzCNp9AAAAABLQQKb9rKwk7qLTQkoEImh
gBFDZtkHDIeFcc7fA2dC+lUS+JkeJAAASJsrH3WYSoMJHnXNtFnua8CR+tMtj5cajHb4HqY0SXslXMZrkH8igEsBnRqZ21bKi8xH
Bh0Zb7Rx0VP8oIH+PtExgbuiSAxK3k5NpgY8GTBLQQKcQQyal7+qKspq8NzfqWhv72TqhxiigPAJtVjRVWbfGtbQVAAASJ0+Npqk
aT4g0x142/CN/6AFfblytioUQI5gt+m1NxP+xO/6r0nqYEick5G0HL+omynxtR+BUU5EXsEzK1bv8+pwrL2me20w//6cM1GsXoBI
mysfcy3SMTOzIXMUwLcbq9G73KcVFNN8F9xhbNwTMpqTLFj+/4i4mPUsP4CvfWXtvN6nVT+9RYR7Rt5ObQoACPgAKQ6AINYNLeGL
+rsJ7Zi0Zp54MqLKW6fmUvLV8jcvB2touKTtnV9ta1Rgu/I9GEYSO0q+F66YsaHoSEq4OUjKc/kKElTLGBeH3W2Tp0jR4ZWvcDEI
4aXOhxwATkmumKyntaw1feMDdB8y1H6LO4qkpvHVryYsGfh8s80ZCDOYbZ6FOHV1rpiv6nRPkVLsJkgRVpdcewW+LuvkGGrAXtON
nIlXrxiY+mAH7CLHO66YrWkHh7z7TvpCQk55/hztnVYXfpAgtbiGthuI5zoyvyyes0fD7GGumKyqEmL8cATFdwG3zrZoz4YxLQp7
3ZPfv0WW5BgxgxdBx6v3vZohrpiwTc8qCX7ZTR6BsOdgAuaY1bJ5voOnosnhm69wMQjhpc6HHEb2ea6YrW3Bo5kP7AVp20GLNLbF
bI3tPqdXl3Wdr1lnmjIQZyg5noeIdUWumK/qdE+a3gekO3MlvvvBlui7fGKlJrQL2nGzkRkTGJj6YAfsnsc7rpitaQc2xoMvg9Vy
7Ort6Shkw6ZHY/Fh5q1sPRHOdGV+TZizRMSsYa6YrKoSY0fLpUhGVxuEnpGPaQqEfK1v2e/fostyDBjBi6DjDNR7NEOumLBm8Q5q
q3NhlZjwjYBbvtapF9duS6dI0eGbr3AxCOGlzoccRvZJrpisp7WdUFeXKeIzWBiNKNI0mX6fU6r6iwbcfLPNGQgzmG2eh4h1da6Y
r+p0T5GUc4nxhc0LzPeSWQHM4qUmtARMcbORGRMYmPpgB+wixzuumK1pBzaDh2rdxahuKGTgWAiHhEVn4sPNWth6I5zoyvybMT+L
0nYxrpisqhJjR8ulSEZXG4SeM9hBy8Skvc0R78zxy3IMGMGLoOMM1Hs0Qa6YsGbxDl8masKVk/j01TBSmLGHW6zrzosnhm69wMQj
hqIzBMazeyWumKyntZ2CCJ4KbvGqpEGScAsiHT4rw4EWDPw5Z5oyEGcoOZ6EiHV1rpiv6nRPmpsNqF7WaaQydZvLDXgUlGmgb3ON
nIlXrxiY+mAH7K7HO66YrWkHNsaDL4PVcuzp5UtGZNHkaxPxYeatbDcRznRlfk2Ys0SkrGGumKyqEBi+74lxxrBp6Jbixd0KtJWo
lKnvzPPLcgwYwYug4wzXe0RDrpiwZvEOaqtzYZWY8I2AWclaB7fQR7unCPnhm69wMQjhpc6HHEb2Sa6YrKe1nVBXlyniM1gYjRyk
x31+n4PBwLrI3AyzzRkIM5htnoeIdXWumK/qdE+a3gekO3MlvvvBlwRVx2KlDXyb2nGzkRkTGJj6YAfsnsc7rpitaQc2xoMvg9Vy
7Ort6Shk0eRrE/Fh5q1sPRHOdGV+TZizRKSsYa6YrKoSY0fLpUhGVxuEntAL9qK0lbU4ee/SeUtyDBjBi6DjDNR7NEGumLBm8Q5q
q3NhlZjwjYBawrBgg0nPvZ0+SeGbr3AxCOGlzocdRvZJrpisp7WeM/uMD/17pzUMxNDNyx3j08O8iwTuQrPNGQgzmG2eh+h1da6Y
r+p0T5reB6Q7cyb1RLGVqFeBlwLqfJRMcbORFRMYmPpgB+wOxzuuT2dnUwAEuLwAAAAAAACcCo2YAwAAAKRVOmgBKNi1N5rk1dbs
ZCP20ns1Zl0e7W+0leZ8krJ3kaDfbI+iYJm6tUieQKw=
""")

    private val realVorbisBytes = decodeFixture("""
T2dnUwACAAAAAAAAAADa7szQAAAAAAQgCdsBHgF2b3JiaXMAAAAAAQB9AAAAAAAAEKQAAAAAAAC4AU9nZ1MAAAAAAAAAAAAA2u7M
0AEAAAANIPVYD0D/////////////////MgN2b3JiaXMNAAAATGF2ZjU5LjI3LjEwMAEAAAAfAAAAZW5jb2Rlcj1MYXZjNTkuMzcu
MTAwIGxpYnZvcmJpcwEFdm9yYmlzH0JDVgEAAAEAGGNUKUaZUtJKiRlzlDFGmWKSSomlhBZCSJ1zFFOpOdeca6y5tSCEEBpTUCkF
mVKOUmkZY5ApBZlSEEtJJXQSOiedYxBbScHWmGuLQbYchA2aUkwpxJRSikIIGVOMKcWUUkpCByV0DjrmHFOOSihBuJxzq7WWlmOL
qXSSSuckZExCSCmFkkoHpVNOQkg1ltZSKR1zUlJqQegghBBCtiCEDYLQkFUAAAEAwEAQGrIKAFAAABCKoRiKAoSGrAIAMgAABKAo
juIojiM5kmNJFhAasgoAAAIAEAAAwHAUSZEUybEkS9IsS9NEUVV91TZVVfZ1Xdd1Xdd1IDRkFQAAAQBASKeZpRogwgxkGAgNWQUA
IAAAAEYowhADQkNWAQAAAQAAYig5iCa05nxzjoNmOWgqxeZ0cCLV5kluKubmnHPOOSebc8Y455xzinJmMWgmtOaccxKDZiloJrTm
nHOexOZBa6q05pxzxjmng3FGGOecc5q05kFqNtbmnHMWtKY5ai7F5pxzIuXmSW0u1eacc84555xzzjnnnHOqF6dzcE4455xzovbm
Wm5CF+eccz4Zp3tzQjjnnHPOOeecc84555xzgtCQVQAAEAAAQRg2hnGnIEifo4EYRYhpyKQH3aPDJGgMcgqpR6OjkVLqIJRUxkkp
nSA0ZBUAAAgAACGEFFJIIYUUUkghhRRSiCGGGGLIKaecggoqqaSiijLKLLPMMssss8wy67CzzjrsMMQQQwyttBJLTbXVWGOtueec
aw7SWmmttdZKKaWUUkopCA1ZBQCAAAAQCBlkkEFGIYUUUoghppxyyimooAJCQ1YBAIAAAAIAAAA8yXNER3RER3RER3RER3REx3M8
R5RESZRESbRMy9RMTxVV1ZVdW9Zl3fZtYRd23fd13/d149eFYVmWZVmWZVmWZVmWZVmWZVmC0JBVAAAIAACAEEIIIYUUUkghpRhj
zDHnoJNQQiA0ZBUAAAgAIAAAAMBRHMVxJEdyJMmSLEmTNEuzPM3TPE30RFEUTdNURVd0Rd20RdmUTdd0Tdl0VVm1XVm2bdnWbV+W
bd/3fd/3fd/3fd/3fd/3dR0IDVkFAEgAAOhIjqRIiqRIjuM4kiQBoSGrAAAZAAABACiKoziO40iSJEmWpEme5VmiZmqmZ3qqqAKh
IasAAEAAAAEAAAAAACia4imm4imi4jmiI0qiZVqipmquKJuy67qu67qu67qu67qu67qu67qu67qu67qu67qu67qu67qu67ouEBqy
CgCQAADQkRzJkRxJkRRJkRzJAUJDVgEAMgAAAgBwDMeQFMmxLEvTPM3TPE30RE/0TE8VXdEFQkNWAQCAAAACAAAAAAAwJMNSLEdz
NEmUVEu1VE21VEsVVU9VVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVVU1TdM0TSA0ZCUAAAQAwGKNweUgISUl5d4QwhCT
njEmIbVeIQSRkt4xBhWDnjKiDHLeQuMQgx4IDVkRAEQBAADGIMcQc8g5R6mTEjnnqHSUGuccpY5SZynFmGLNKJXYUqyNc45SR62j
lGIsLXaUUo2pxgIAAAIcAAACLIRCQ1YEAFEAAIQxSCmkFGKMOaecQ4wp55hzhjHmHHOOOeegdFIq55x0TkrEGHOOOaecc1I6J5Vz
TkonoQAAgAAHAIAAC6HQkBUBQJwAgEGSPE/yNFGUNE8URVN0XVE0XdfyPNX0TFNVPdFUVVNVbdlUVVmWPM80PdNUVc80VdVUVVk2
VVWWRVXVbdN1ddt0Vd2Wbdv3XVsWdlFVbd1UXds3Vdf2Xdn2fVnWdWPyPFX1TNN1PdN0ZdV1bVt1XV33TFOWTdeVZdN1bduVZV13
Zdn3NdN0XdNVZdl0Xdl2ZVe3XVn2fdN1hd+VZV9XZVkYdl33hVvXleV0Xd1XZVc3Vln2fVvXheHWdWGZPE9VPdN0Xc80XVd1XV9X
XdfWNdOUZdN1bdlUXVl2Zdn3XVfWdc80Zdl0Xds2XVeWXVn2fVeWdd10XV9XZVn4VVf2dVnXleHWbeE3Xdf3VVn2hVeWdeHWdWG5
dV0YPlX1fVN2heF0Zd/Xhd9Zbl04ltF1fWGVbeFYZVk5fuFYlt33lWV0XV9YbdkYVlkWhl/4neX2feN4dV0Zbt3nzLrvDMfvpPvK
09VtY5l93VlmX3eO4Rg6v/Djqaqvm64rDKcsC7/t68az+76yjK7r+6osC78q28Kx677z/L6wLKPs+sJqy8Kw2rYx3L5uLL9wHMtr
68ox675RtnV8X3gKw/N0dV15Zl3H9nV040c4fsoAAIABBwCAABPKQKEhKwKAOAEAjySJomRZoihZliiKpui6omi6rqRppqlpnmla
mmeapmmqsimarixpmmlanmaamqeZpmiarmuapqyKpinLpmrKsmmasuy6sm27rmzbomnKsmmasmyapiy7sqvbruzquqRZpql5nmlq
nmeapmrKsmmarqt5nmp6nmiqniiqqmqqqq2qqixbnmeamuippieKqmqqpq2aqirLpqrasmmqtmyqqm27quz6sm3rummqsm2qpi2b
qmrbruzqsizbui9pmmlqnmeamueZpmmasmyaqitbnqeaniiqquaJpmqqqiybpqrKlueZqieKquqJnmuaqirLpmraqmmatmyqqi2b
pirLrm37vuvKsm6qqmybqmrrpmrKsmzLvu/Kqu6KpinLpqrasmmqsi3bsu/Lsqz7omnKsmmqsm2qqi7Lsm0bs2z7umiasm2qpi2b
qirbsi37uizbuu/Krm+rqqzrsi37uu76rnDrujC8smz7qqz6uivbum/rMtv2fUTTlGVTNW3bVFVZdmXZ9mXb9n3RNG1bVVVbNk3V
tmVZ9n1Ztm1hNE3ZNlVV1k3VtG1Zlm1htmXhdmXZt2Vb9nXXlXVf133j12Xd5rqy7cuyrfuqq/q27vvCcOuu8AoAABhwAAAIMKEM
FBqyEgCIAgAAjGGMMQiNUs45B6FRyjnnIGTOQQghlcw5CCGUkjkHoZSUMucglJJSCKGUlFoLIZSUUmsFAAAUOAAABNigKbE4QKEh
KwGAVAAAg+NYlueZomrasmNJnieKqqmqtu1IlueJommqqm1bnieKpqmqruvrmueJommqquvqumiapqmqruu6ui6aoqmqquu6sq6b
pqqqriu7suzrpqqqquvKriz7wqq6rivLsm3rwrCqruvKsmzbtm/cuq7rvu/7wpGt67ou/MIxDEcBAOAJDgBABTasjnBSNBZYaMhK
ACADAIAwBiGDEEIGIYSQUkohpZQSAAAw4AAAEGBCGSg0ZEUAECcAABhDKaSUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJIKaWU
UkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKqaSUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWU
UkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWU
UkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWU
UkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKZVSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRS
SimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUkoppZRSSimllFJKKaWUUgoAkIpwAJB6MKEMFBqyEgBIBQAA
jFFKKcacgxAx5hhj0EkoKWLMOcYclJJS5RyEEFJpLbfKOQghpNRSbZlzUlqLMeYYM+ekpBRbzTmHUlKLseaaa+6ktFZrrjXnWlqr
Ndecc825tBZrrjnXnHPLMdecc8455xhzzjnnnHPOBQDgNDgAgB7YsDrCSdFYYKEhKwGAVAAAAhmlGHPOOegQUow55xyEECKFGHPO
OQghVIw55xx0EEKoGHPMOQghhJA55xyEEEIIIXMOOugghBBCBx2EEEIIoZTOQQghhBBKKCGEEEIIIYQQOgghhBBCCCGEEEIIIYRS
SgghhBBCCaGUUAAAYIEDAECADasjnBSNBRYashIAAAIAgByWoFLOhEGOQY8NQcpRMw1CTDnRmWJOajMVU5A5EJ10EhlqQdleMgsA
AIAgACDABBAYICj4QgiIMQAAQYjMEAmFVbDAoAwaHOYBwANEhEQAkJigSLu4gC4DXNDFXQdCCEIQglgcQAEJODjhhife8IQbnKBT
VOogAAAAAAAOAOABAOCgACIimquwuMDI0Njg6PAIAAAAAAAaAPgAADg+gIiI5iosLjAyNDY4OjwCAAAAAAAAAACAgIAAAAAAAEAA
AACAgE9nZ1MABAB9AAAAAAAA2u7M0AIAAAC9rW8/IRYtICAgICEgICAgICAgICAgICAgISAgICAhICAgICAkV1QxeU1rAAQAAPCX
AboPIT0fXbxWFA86KuvcKQA6+FkBAAkXAAAAAAAAAACA+XwOdwdJ6/G/++/49PSagYfzG+ovIAF+KpvwIQAC/j1AfXBSAAAAAAAA
AAAAAO4KAADA4u6LBH4qm/AhAAL+XaA+OCkAAAAAAAAAAAAAqwEAACCJ000Afiqb8CEAAv5doD44KQAAAAAAAAAAAAC9AQAABX+X
TQB+KpvwIQAC/j1AfXBSAAAAAAAAAAAAAM4KAABA5e4ZAH4qm+ghAErw9wLnY3BSAAAAAAAAAAAAAJ5zAAAA4+6dAH4qm/AhAAL+
PcD5CJwUAAAAAAAAAAAAgOcCAAAw7j4Ffiqb8CEAAv49QH1wUgAAAAAAAAAAAACeWwAAAMYHb2V+KpvwIQAC/j1AfXBSAAAAAAAA
AAAAAHoNAADAPrfWCH4qm+ghAErw9wLnY3BSAAAAAAAAAAAAANQAABCgnakRfiqb8CEAAv49QH1wUgAAAAAAAAAAAADuGgAAQG9z
hxF+KpvwIQAC/j1AfXBSAAAAAAAAAAAAAD4jAAAAi+qHDH4qm/AhAAL+PcD5CJwUAAAAAAAAAAAAgE8HAACwqL4Cfiqb8CEAAv49
QH1wUgAAAAAAAAAAAAA+7QAAABbVbwl+KpvwIQAC/j1AfXBSAAAAAAAAAAAAAO4KAABAe7zFAH4qm+ghAErw9wLnY3BSAAAAAAAA
AAAAAFQAAFAQCxMDfiqb8CEAAv49QH1wUgAAAAAAAAAAAAB6BQAAwJ9bZwB+KpvwIQAC/j1AfXBSAAAAAAAAAAAAAJ6zAAAAxnfv
JH4qm/AhAAL+PcD5CJwUAAAAAAAAAAAAgOcCAAAw7j4Dfiqb6CEASvD3An3E4KQAAAAAAAAAAAAAPDcAAADG3VsFfiqb8CEAAv49
QH1wUgAAAAAAAAAAAADOGgAAQOXuGwF+KpvwIQAC/l2gPjgpAAAAAAAAAAAAAL0JAAAB9kGrKX4qm+AhAArw7wI5DE4KAAAAAAAA
AAAAwGoCAEBApoUpfiqb8CEAAv49QH1wUgAAAAAAAAAAAADuGgAAQHf3mRF+KpvoIQBK8PcC52NwUgAAAAAAAAAAAAA+QwAAAAfu
hwJ+KpvoIQBK8PcC52NwUgAAAAAAAAAAAAA+AwAAAAf8Fn4qm/AhAAL+PUB9cFIAAAAAAAAAAAAA7goAAMDi7osEfiqb8CEAAv5d
oD44KQAAAAAAAAAAAACrAQAAIInTTQB+KpvwIQAC/l2gPjgpAAAAAAAAAAAAAL0BAAAFf5dNAH4qm/AhAAL+PUB9cFIAAAAAAAAA
AAAAzgoAAEDl7hkAXirr5CEARhBaUBSAkwIAAAAAAAAAAABwzgGQc7lOZB3d8soDPolquVUAOTuecAMu9kQP6MeTgIkqAAAQY/Bp
u32G222fr8cwmMJAwBCgr+ajvLadshwpfq3ZKWs7r/h1xX5bu/PWX2t2shyv+FY2wmPxdECHBzzgAUAD
""")

    @Test
    fun streamingOpusPublishesOnlyCompleteAudioAndKeepsExistingFiles() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("mix-stream").toFile()
        val target = File(dir, "Mix.opus")
        val tags = AudioTags("Микс", "Artist", "Album", "2026", ByteArray(91000) { it.toByte() })
        // A trailing 512 KiB EBML Void forces a second range after the audio packets.
        val void = byteArrayOf(0xec.toByte(), 0x28, 0, 0) + ByteArray(524288)
        val data = realWebMBytes + void
        fun source(failure: Exception? = null) = YoutubeAudioSource(data.size.toLong(), "webm", 160) { start, end ->
            if (start > 0) {
                if (failure != null) throw failure
                assertFalse(target.exists())
                assertTrue(scanDownloadedTrackPaths(dir.path).isEmpty())
            }
            data.copyOfRange(start.toInt(), end.toInt() + 1)
        }
        try {
            assertFailsWith<YoutubeReadFailure> {
                writeYoutubeFile(target.path, source(java.io.IOException("disconnect")), tags, 1000) {}
            }
            assertTrue(dir.listFiles()!!.isEmpty())
            assertFailsWith<CancellationException> {
                writeYoutubeFile(target.path, source(CancellationException()), tags, 1000) {}
            }
            assertTrue(dir.listFiles()!!.isEmpty())
            assertFailsWith<YoutubeReadFailure> {
                writeYoutubeFile(target.path, source(), tags, 3600000) {}
            }
            assertTrue(dir.listFiles()!!.isEmpty())
            assertFailsWith<IllegalStateException> {
                writeYoutubeFile(target.path, source(), tags, 1000) { error("version changed") }
            }
            assertTrue(dir.listFiles()!!.isEmpty())
            val result = writeYoutubeFile(target.path, source(), tags, 1000) { assertFalse(target.exists()) }
            assertEquals(1000L, result.durationMs)
            assertEquals("Микс", AudioHeaderParser.extractAudioMetadata(target).title)
            kotlin.test.assertContentEquals(tags.cover, AudioHeaderParser.extractCoverArtBytes(target))
            assertEquals(listOf(target), dir.listFiles()?.toList())
            val bytes = target.readBytes()
            assertFailsWith<IllegalStateException> { writeYoutubeFile(target.path, source(), tags, 1000) {} }
            kotlin.test.assertContentEquals(bytes, target.readBytes())
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun opusDownloadsKeepDurationAndStoreCommentsAcrossOggPages() = kotlinx.coroutines.runBlocking {
        val dir = java.nio.file.Files.createTempDirectory("opustags").toFile()
        try {
            for ((input, ext) in listOf(realWebMBytes to "webm", realOpusBytes to "opus")) {
                val cover = ByteArray(85000) { it.toByte() }
                val tagged = io.github.audiz.util.AudioMetadataTagger.prepareFile(
                    input, ext, "Название", "Artist", "Album", "2026", cover,
                )
                assertEquals("opus", tagged.extension)
                val text = tagged.bytes.decodeToString()
                assertTrue(text.startsWith("OggS"))
                for (field in listOf("OpusHead", "OpusTags", "TITLE=Название", "ARTIST=Artist", "ALBUM=Album", "DATE=2026", "METADATA_BLOCK_PICTURE=")) {
                    assertTrue(field in text, field)
                }
                val info = saveVerifiedTrackFile(dir.absolutePath, "Artist", "Artist — $ext.opus", tagged.bytes)
                assertTrue(info.isValid, info.error.orEmpty())
                assertEquals("Opus/Ogg", info.format)
                val savedFile = File(info.path)
                val tags = AudioHeaderParser.extractAudioMetadata(savedFile)
                assertEquals("Название", tags.title)
                assertEquals("Artist", tags.artist)
                assertEquals("Album", tags.album)
                kotlin.test.assertContentEquals(cover, AudioHeaderParser.extractCoverArtBytes(savedFile))
                assertEquals(1000L, info.durationMs)
            }
            val unsupported = io.github.audiz.util.AudioMetadataTagger.prepareFile(
                realWebMBytes.copyOf(50), "webm", "Title", "Artist", null, null, null,
            )
            assertEquals("webm", unsupported.extension)
            assertEquals(50, unsupported.bytes.size)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun realWebMPassesTaggingStrictSaveAndLibraryScanWithoutByteChanges() {
        val tempDir = java.nio.file.Files.createTempDirectory("verified_real_webm").toFile()
        try {
            val tagged = io.github.audiz.util.AudioMetadataTagger.embedMetadata(
                realWebMBytes, "webm", "Track", "Artist", "Album", "2026", null,
            )
            assertTrue(realWebMBytes.contentEquals(tagged), "WebM нельзя начинать с ID3")
            val info = saveVerifiedTrackFile(
                tempDir.absolutePath, "Artist", "Artist — Track.webm", tagged,
            )
            assertTrue(info.isValid, info.error.orEmpty())
            assertEquals("WebM", info.format)
            assertTrue(info.durationMs in 950L..1_100L, "WebM duration=${info.durationMs}")
            assertTrue(File(info.path).readBytes().contentEquals(realWebMBytes))

            val paths = scanDownloadedTrackPaths(tempDir.absolutePath)
            assertEquals(listOf(info.path.replace('\\', '/')), paths)
            val tracks = scanDownloadedTracks(tempDir.absolutePath)
            assertEquals(1, tracks.size)
            assertEquals("Track", tracks.single().title)
            assertTrue(tracks.single().durationMs in 950L..1_100L)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun realOggDurationsAndTaggingAreSafeEvenWithPartFileNames() {
        val tempDir = java.nio.file.Files.createTempDirectory("verified_real_ogg").toFile()
        try {
            val fixtures = listOf(
                Triple("opus", realOpusBytes, "Opus/Ogg"),
                Triple("ogg", realVorbisBytes, "Ogg"),
            )
            for ((extension, bytes, expectedFormat) in fixtures) {
                val part = File(tempDir, ".network-$extension.part")
                part.writeBytes(bytes)
                val partDuration = io.github.audiz.util.AudioHeaderParser.extractAudioDuration(part)
                assertTrue(partDuration in 900L..1_100L, "$extension .part duration=$partDuration")

                val tagged = io.github.audiz.util.AudioMetadataTagger.embedMetadata(
                    bytes, extension, "Track $extension", "Artist", "Album", "2026", null,
                )
                assertTrue(bytes.contentEquals(tagged), "$extension нельзя начинать с ID3")
                val info = saveVerifiedTrackFile(
                    tempDir.absolutePath, "Artist", "Artist — Track.$extension", tagged,
                )
                assertTrue(info.isValid, "$extension: ${info.error}")
                assertEquals(expectedFormat, info.format)
                assertTrue(info.durationMs in 900L..1_100L, "$extension duration=${info.durationMs}")
            }
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun webmAndLegacyMp4AreListedResolvedDeletedAndCleared() {
        val tempDir = java.nio.file.Files.createTempDirectory("webm_mp4_library").toFile()
        try {
            val webmInfo = saveVerifiedTrackFile(
                tempDir.absolutePath, "Artist", "Artist — Track.webm", realWebMBytes,
            )
            assertTrue(webmInfo.isValid, webmInfo.error.orEmpty())
            saveTrackFile(
                tempDir.absolutePath, "Artist", "Artist — Legacy.mp4", "old mp4 placeholder".toByteArray(),
            )
            val artistDir = File(tempDir, "Artist")
            assertEquals(2, scanDownloadedTrackPaths(tempDir.absolutePath).size)
            assertEquals(2, scanDownloadedTracks(tempDir.absolutePath).size)
            assertEquals(2, listFolderContents(artistDir.absolutePath, tempDir.absolutePath).tracks.size)

            assertTrue(deleteTrackFile(tempDir.absolutePath, "Artist", "Track", webmInfo.path))
            assertTrue(deleteTrackFile(tempDir.absolutePath, "Artist", "Legacy", null))

            saveTrackFile(tempDir.absolutePath, "Artist", "Artist — Track.webm", realWebMBytes)
            saveTrackFile(tempDir.absolutePath, "Artist", "Artist — Legacy.mp4", "old".toByteArray())
            assertEquals(2, clearAllDownloadedMusic(tempDir.absolutePath))
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun temporaryAudioFileKeepsRealExtensionAndDoesNotHideTheFile() {
        val parent = File("/music/LQ/Artist")
        val fixtures = mapOf(
            "Artist — Track.mp3" to "Artist — Track.123.part.mp3",
            "Artist — Track.webm" to "Artist — Track.123.part.webm",
            "Artist — Track.ogg" to "Artist — Track.123.part.ogg",
        )
        for ((finalName, expectedName) in fixtures) {
            val output = File(parent, finalName)
            val temporary = temporaryAudioFile(output, nonce = 123L)
            assertEquals(parent.absolutePath, temporary.parentFile.absolutePath)
            assertEquals(expectedName, temporary.name)
            assertEquals(output.extension, temporary.extension)
            assertFalse(temporary.name.startsWith("."), "Имя не должно начинаться со скрытой точки")
            assertFalse(temporary.name.endsWith(".part"), "Последним суффиксом должно быть аудиорасширение")
        }
    }

    @Test
    fun webmPermissionFailureFallsBackToAppStorageInsteadOfSamePublicFolder() {
        val publicRoot = "/storage/emulated/0/Music/YandexDownloader"
        val appRoot = "/storage/emulated/0/Android/data/io.github.audiz/files/Music/YandexDownloader"
        val fallback = selectStorageFallbackBase(
            basePath = "$publicRoot/LQ",
            defaultRoot = publicRoot,
            additionalRoots = listOf(publicRoot, appRoot),
        )
        assertEquals(File(appRoot, "LQ").absolutePath, fallback)
    }

    @Test
    fun temporaryJsonCacheFileIsVisibleAndKeepsJsonExtension() {
        val target = File("/storage/emulated/0/Music/YandexDownloader/playlists_cache/_user_playlists.json")
        val temporary = temporaryTextFile(target, nonce = 123L)
        assertEquals(target.parentFile.absolutePath, temporary.parentFile.absolutePath)
        assertEquals("_user_playlists.123.tmp.json", temporary.name)
        assertFalse(temporary.name.startsWith("."))
        assertEquals("json", temporary.extension)
    }

    @Test
    fun atomicJsonCacheWriteCreatesAndOverwritesWithoutHiddenOrStaleTemporaryFiles() {
        val tempDir = java.nio.file.Files.createTempDirectory("json_cache_atomic").toFile()
        try {
            val target = File(tempDir, "playlists_cache/_user_playlists.json")
            assertTrue(writeTextFileAtomic(target.absolutePath, "first"))
            assertEquals("first", target.readText())
            assertTrue(writeTextFileAtomic(target.absolutePath, "second"))
            assertEquals("second", target.readText())
            assertEquals(
                listOf("_user_playlists.json"),
                target.parentFile.listFiles().orEmpty().map { it.name },
            )
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifiedTrackSaveRejectsHtmlAndLeavesNoFinalOrPartFile() {
        val tempDir = java.nio.file.Files.createTempDirectory("verified_audio_reject").toFile()
        try {
            kotlin.test.assertFailsWith<IllegalStateException> {
                saveVerifiedTrackFile(tempDir.absolutePath, "Artist", "Artist — Track.mp3", "<html>Cloudflare</html>".toByteArray())
            }
            assertFalse(File(tempDir, "Artist/Artist — Track.mp3").exists())
            assertTrue(File(tempDir, "Artist").listFiles().orEmpty().none { ".part" in it.name })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun verifiedTrackSavePublishesReadableWavAndReportsEstimatedBitrate() {
        val tempDir = java.nio.file.Files.createTempDirectory("verified_audio_success").toFile()
        try {
            val info = saveVerifiedTrackFile(tempDir.absolutePath, "Artist", "Artist — Track.wav", validWavBytes())
            assertTrue(info.isValid, info.error.orEmpty())
            assertEquals("WAV", info.format)
            assertEquals(1_000L, info.durationMs)
            assertEquals(64, info.estimatedBitrateKbps)
            assertTrue(File(info.path).isFile)
            assertTrue(File(info.path).parentFile.listFiles().orEmpty().none { ".part" in it.name })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun wrongDurationDoesNotReplaceExistingTrack() {
        val root = java.nio.file.Files.createTempDirectory("duration_guard").toFile()
        try {
            val file = File(root, "Artist/Artist — Song.wav")
            file.parentFile.mkdirs()
            val old = validWavBytes(16000)
            file.writeBytes(old)
            kotlin.test.assertFailsWith<IllegalStateException> {
                saveVerifiedTrackFile(root.absolutePath, "Artist", file.name, validWavBytes(), 180_000L)
            }
            assertTrue(old.contentEquals(file.readBytes()))
            assertEquals(listOf(file), file.parentFile.listFiles().orEmpty().toList())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun testScanDownloadedTracks() {
        val tempDir = java.nio.file.Files.createTempDirectory("scan_downloaded_test").toFile()
        try {
            val artistDir = File(tempDir, "Test Artist").apply { mkdirs() }
            File(artistDir, "Test Artist — First Song.mp3").writeBytes("ID3dummycontent".toByteArray())
            // Повреждённые метаданные не должны прерывать обход остальных файлов.
            File(artistDir, "Test Artist — Broken Song.flac").writeBytes(
                byteArrayOf('f'.code.toByte(), 'L'.code.toByte(), 'a'.code.toByte(), 'C'.code.toByte(), 0x7F)
            )
            val tracks = scanDownloadedTracks(tempDir.absolutePath)
            assertEquals(2, tracks.size)
            assertTrue(tracks.all { it.id.startsWith("local:") })
            assertTrue(tracks.all { it.title.isNotBlank() })
            assertTrue(tracks.any { it.title == "First Song" })
            assertTrue(tracks.any { it.title == "Broken Song" })
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun downloadedTorrentAppearsWithItsOwnPathEvenWhenTheTitleMatchesHQ() {
        val root = java.nio.file.Files.createTempDirectory("downloaded_torrent").toFile()
        try {
            val files = listOf("Torrent/Album", "HQ/Artist").map { folder ->
                File(root, "$folder/Artist — Song.wav").apply {
                    parentFile.mkdirs()
                    writeBytes(validWavBytes())
                }
            }
            val tracks = scanDownloadedTracks(root.absolutePath)
            assertEquals(files.map { it.absolutePath }.toSet(), tracks.map { it.realId }.toSet())
            assertTrue(tracks.all { it.id == "local:${it.realId}" })
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun testTrackSavingAndPlaylistCache() {
        val tempDir = java.nio.file.Files.createTempDirectory("music_storage_test").toFile()
        try {
            val artist = "Test Artist"
            val title = "Test Song"
            val fileName = "Test Artist — Test Song.mp3"
            val dummyBytes = "ID3dummycontent".toByteArray()

            saveTrackFile(tempDir.absolutePath, artist, fileName, dummyBytes)
            assertTrue(trackFileExists(tempDir.absolutePath, artist, fileName), "Track file should exist")

            val expectedFile = File(File(tempDir, "Test Artist"), fileName)
            assertTrue(localFileExists(expectedFile.absolutePath), "localFileExists should be true")

            val scanned = scanDownloadedTracks(tempDir.absolutePath)
            assertTrue(scanned.isNotEmpty(), "Scanned tracks should contain the saved file")
            assertTrue(scanned.any { it.title == title && it.artists.firstOrNull()?.name == artist })

            val testTracks = scanned
            val playlistName = "My Favorites"
            savePlaylistTracksCache(tempDir.absolutePath, playlistName, testTracks)
            val loadedTracks = loadPlaylistTracksCache(tempDir.absolutePath, playlistName)
            assertTrue(loadedTracks.size == testTracks.size, "Loaded cache should have same count")
            assertTrue(loadedTracks.firstOrNull()?.title == title, "Loaded cache track should match")

            val personalPlaylists = listOf(
                io.github.audiz.models.PersonalPlaylistItemData(
                    playlist = io.github.audiz.models.PersonalPlaylistInfo(
                        title = "Daily Mix",
                        uid = 123L,
                        kind = 3L
                    ),
                    playlistType = "playlist"
                )
            )
            savePersonalPlaylistsCache(tempDir.absolutePath, personalPlaylists)
            val loadedPersonal = loadPersonalPlaylistsCache(tempDir.absolutePath)
            assertTrue(loadedPersonal.size == 1, "Personal playlist cache should have 1 item")
            assertTrue(loadedPersonal.first().playlist?.title == "Daily Mix")

            val editorialShowcase = io.github.audiz.models.EditorialShowcaseData(
                charts = listOf(
                    io.github.audiz.models.ChartCollection(
                        chartId = "russia",
                        title = "Чарт • Россия",
                        trackCount = 1,
                        tracks = listOf(
                            io.github.audiz.models.ChartTrackEntry(
                                track = io.github.audiz.models.FullTrackInfo(id = "101", title = "Chart Track"),
                                chart = io.github.audiz.models.ChartPositionInfo(position = 1, progress = "up", shift = 2)
                            )
                        )
                    )
                ),
                newPlaylists = listOf(
                    io.github.audiz.models.PlaylistInfo(uid = 1L, kind = 2L, title = "Новые хиты", trackCount = 20)
                ),
                newReleases = listOf(
                    io.github.audiz.models.NewReleaseAlbum(id = 99L, title = "Новый релиз", artists = listOf("Исполнитель"), year = 2026)
                )
            )
            saveEditorialShowcaseCache(tempDir.absolutePath, editorialShowcase)
            val loadedShowcase = loadEditorialShowcaseCache(tempDir.absolutePath)
            assertTrue(loadedShowcase != null && loadedShowcase.charts.size == 1, "Editorial showcase cache should have 1 chart")
            assertTrue(loadedShowcase.newPlaylists.firstOrNull()?.title == "Новые хиты")
            assertTrue(loadedShowcase.newReleases.firstOrNull()?.id == 99L)

            val waveCatalog = io.github.audiz.models.WavePersonalCatalog(
                personalStations = listOf(
                    io.github.audiz.models.WaveThemeOption(
                        id = "mood:active",
                        title = "Энергичное",
                        seeds = listOf("mood:active"),
                        categoryId = "mood",
                        isPersonal = true
                    )
                ),
                categories = listOf(
                    io.github.audiz.models.WaveThemeCategory(
                        id = "activity",
                        title = "Занятия",
                        items = listOf(
                            io.github.audiz.models.WaveThemeOption(
                                id = "activity:workout",
                                title = "Тренировка",
                                seeds = listOf("activity:workout"),
                                categoryId = "activity"
                            )
                        )
                    )
                )
            )
            saveWaveCatalogCache(tempDir.absolutePath, waveCatalog)
            val loadedWaveCatalog = loadWaveCatalogCache(tempDir.absolutePath)
            assertTrue(loadedWaveCatalog != null && loadedWaveCatalog.personalStations.size == 1, "Wave catalog cache should have 1 personal station")
            assertTrue(loadedWaveCatalog.categories.firstOrNull()?.title == "Занятия")

            val deleted = deleteTrackFile(tempDir.absolutePath, artist, title, expectedFile.absolutePath)
            assertTrue(deleted, "Track should be deleted")
            assertTrue(!trackFileExists(tempDir.absolutePath, artist, fileName), "Track should no longer exist")

            val clearedCount = clearPlaylistsCache(tempDir.absolutePath)
            assertTrue(clearedCount >= 1, "At least one cache file should be cleared")
            val cacheAfter = loadPlaylistTracksCache(tempDir.absolutePath, playlistName)
            assertTrue(cacheAfter.isEmpty(), "Cache should be empty after clear")

            val expiredPlaylist = "Old Playlist"
            savePlaylistTracksCache(tempDir.absolutePath, expiredPlaylist, testTracks)
            val cacheFile = java.io.File(tempDir, "playlists_cache").listFiles()?.firstOrNull { it.name.startsWith("Old Playlist") }
            assertTrue(cacheFile != null && cacheFile.exists(), "Cache file should exist")
            cacheFile.setLastModified(System.currentTimeMillis() - 8L * 24 * 60 * 60 * 1000L)
            val loadedExpired = loadPlaylistTracksCache(tempDir.absolutePath, expiredPlaylist)
            assertTrue(loadedExpired.isEmpty(), "Expired cache (> 7 days) should not be loaded")
            assertTrue(!cacheFile.exists(), "Expired cache file should be deleted automatically")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testLocalPlaylistsAndM3u8Export() {
        val tempDir = java.nio.file.Files.createTempDirectory("local_playlist_test").toFile()
        try {
            val artist = "Rock Band"
            val title = "Awesome Track"
            val fileName = "Rock Band — Awesome Track.mp3"
            val dummyBytes = "ID3dummycontent".toByteArray()

            saveTrackFile(tempDir.absolutePath, artist, fileName, dummyBytes)
            val trackFile = File(File(tempDir, artist), fileName)
            assertTrue(trackFile.exists(), "Track file should exist")

            val tracks = getTracksFromLocalPaths(listOf(trackFile.absolutePath))
            assertTrue(tracks.size == 1, "Should find 1 track")
            assertTrue(tracks[0].title == title)
            assertTrue(tracks[0].artists.first().name == artist)

            val playlist = io.github.audiz.models.LocalPlaylist(
                id = "pl-1",
                title = "Road Trip",
                description = "For driving",
                createdAt = 1000L,
                updatedAt = 1000L,
                trackPaths = listOf(trackFile.absolutePath)
            )
            saveLocalPlaylists(tempDir.absolutePath, listOf(playlist))
            val loaded = loadLocalPlaylists(tempDir.absolutePath)
            assertTrue(loaded.size == 1, "Should load 1 local playlist")
            assertTrue(loaded[0].title == "Road Trip")
            assertTrue(loaded[0].trackPaths.size == 1)

            val m3u8Path = exportPlaylistToM3u8(tempDir.absolutePath, loaded[0], tracks)
            assertTrue(m3u8Path.isNotBlank(), "M3U8 path should not be blank")
            val m3u8File = File(m3u8Path)
            assertTrue(m3u8File.exists(), "M3U8 file should exist")
            val content = m3u8File.readText()
            assertTrue(content.contains("#EXTM3U"), "Should contain #EXTM3U header")
            assertTrue(content.contains("#PLAYLIST:Road Trip"), "Should contain playlist name")
            assertTrue(content.contains(trackFile.absolutePath), "Should contain track file path")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testYandexPlaylistDiffJsonAndModels() {
        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; encodeDefaults = true }

        val playlist = io.github.audiz.models.PlaylistInfo(
            uid = 123456L,
            title = "Cloud Hits",
            description = "My best hits",
            trackCount = 10,
            kind = 1001L,
            revision = 5
        )
        val encodedPlaylist = json.encodeToString(io.github.audiz.models.PlaylistInfo.serializer(), playlist)
        assertTrue(encodedPlaylist.contains("\"revision\":5"), "JSON should contain revision")
        val decodedPlaylist = json.decodeFromString(io.github.audiz.models.PlaylistInfo.serializer(), encodedPlaylist)
        assertTrue(decodedPlaylist.revision == 5, "Decoded playlist should have revision 5")

        val details = io.github.audiz.models.YandexPlaylistDetails(
            uid = 123456L,
            kind = 1001L,
            title = "Cloud Hits",
            revision = 5,
            trackCount = 2,
            tracks = listOf(
                io.github.audiz.models.YandexPlaylistTrackItem(id = "111", albumId = 222L, title = "Song A", artist = "Artist A"),
                io.github.audiz.models.YandexPlaylistTrackItem(id = "333", albumId = 444L, title = "Song B", artist = "Artist B")
            )
        )
        val encodedDetails = json.encodeToString(io.github.audiz.models.YandexPlaylistDetails.serializer(), details)
        val decodedDetails = json.decodeFromString(io.github.audiz.models.YandexPlaylistDetails.serializer(), encodedDetails)
        assertTrue(decodedDetails.tracks.size == 2, "Should decode 2 tracks")
        assertTrue(decodedDetails.tracks[0].id == "111", "First track id should be 111")
        assertTrue(decodedDetails.tracks[1].artist == "Artist B", "Second track artist should be Artist B")

        val insertDiff = """[{"op": "insert", "at": 0, "tracks": [{"id": 111, "albumId": 222}]}]"""
        val deleteDiff = """[{"op": "delete", "from": 0, "to": 1}]"""
        val parsedInsert = json.parseToJsonElement(insertDiff)
        val parsedDelete = json.parseToJsonElement(deleteDiff)
        assertTrue(parsedInsert is kotlinx.serialization.json.JsonArray, "Insert diff should be JSON array")
        assertTrue(parsedDelete is kotlinx.serialization.json.JsonArray, "Delete diff should be JSON array")
    }

    @Test
    fun testYandexPlaylistRenameAndCacheUpdate() {
        val tempDir = java.io.File(System.getProperty("java.io.tmpdir"), "yandex_test_rename_${System.currentTimeMillis()}")
        tempDir.mkdirs()
        try {
            val initial = io.github.audiz.models.PlaylistInfo(
                uid = 99999L,
                title = "Original Name",
                description = "Custom description",
                trackCount = 15,
                kind = 1002L,
                revision = 3,
                coverUri = "avatars.yandex.net/get-music-content/123/%%"
            )
            saveUserPlaylistsCache(tempDir.absolutePath, listOf(initial))
            val loaded1 = loadUserPlaylistsCache(tempDir.absolutePath)
            assertEquals(1, loaded1.size)
            assertEquals("Original Name", loaded1[0].title)

            val renamed = loaded1[0].copy(title = "Renamed Hits", revision = 4)
            saveUserPlaylistsCache(tempDir.absolutePath, listOf(renamed))
            val loaded2 = loadUserPlaylistsCache(tempDir.absolutePath)
            assertEquals(1, loaded2.size)
            assertEquals("Renamed Hits", loaded2[0].title)
            assertEquals(15, loaded2[0].trackCount)
            assertEquals("Custom description", loaded2[0].description)
            assertEquals(4, loaded2[0].revision)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testTrackPlaylistPresenceLogic() {
        val track1 = io.github.audiz.models.FullTrackInfo(
            id = "12345:678",
            realId = "/music/Band - Hit.mp3",
            title = "Hit",
            available = true,
            artists = listOf(io.github.audiz.models.FullArtistInfo(id = 1L, name = "Band"))
        )
        val track2 = io.github.audiz.models.FullTrackInfo(
            id = "99999",
            realId = null,
            title = "Solo Song",
            available = true,
            artists = listOf(io.github.audiz.models.FullArtistInfo(id = 2L, name = "Solo"))
        )

        val localPlaylist = io.github.audiz.models.LocalPlaylist(
            id = "local-1",
            title = "Favorites",
            description = "",
            createdAt = 0L,
            updatedAt = 0L,
            trackPaths = listOf("/music/Band - Hit.mp3")
        )

        val userPlaylistsTrackIds = mutableMapOf<Long, Set<String>>(
            1001L to setOf("99999", "88888"),
            1002L to setOf("12345")
        )

        val isTrackInLocal: (io.github.audiz.models.LocalPlaylist, io.github.audiz.models.FullTrackInfo) -> Boolean = { pl, tr ->
            val cleanPath = (tr.realId ?: tr.id).removePrefix("local:")
            val rawId = tr.id.removePrefix("local:")
            pl.trackPaths.any { path ->
                path == cleanPath || path == rawId || path == tr.id || (cleanPath.isNotBlank() && path.endsWith(cleanPath))
            }
        }

        val isTrackInAny: (io.github.audiz.models.FullTrackInfo) -> Boolean = { tr ->
            val inLocal = listOf(localPlaylist).any { isTrackInLocal(it, tr) }
            if (inLocal) true
            else {
                val cleanTrackId = (tr.realId?.ifBlank { null } ?: tr.id).removePrefix("local:").substringBefore(":")
                val rawTrackId = tr.id.removePrefix("local:").substringBefore(":")
                userPlaylistsTrackIds.values.any { ids ->
                    ids.contains(cleanTrackId) || ids.contains(rawTrackId) || ids.contains(tr.id)
                }
            }
        }

        val getCount: (io.github.audiz.models.FullTrackInfo) -> Int = { tr ->
            var count = listOf(localPlaylist).count { isTrackInLocal(it, tr) }
            val cleanTrackId = (tr.realId?.ifBlank { null } ?: tr.id).removePrefix("local:").substringBefore(":")
            val rawTrackId = tr.id.removePrefix("local:").substringBefore(":")
            for (ids in userPlaylistsTrackIds.values) {
                if (ids.contains(cleanTrackId) || ids.contains(rawTrackId) || ids.contains(tr.id)) {
                    count++
                }
            }
            count
        }

        assertTrue(isTrackInAny(track1), "track1 should be detected in playlist")
        assertEquals(2, getCount(track1), "track1 is in local-1 and cloud 1002L (by cleanId 12345)")

        assertTrue(isTrackInAny(track2), "track2 should be detected in cloud playlist 1001L")
        assertEquals(1, getCount(track2), "track2 is in 1 cloud playlist")

        val track3 = io.github.audiz.models.FullTrackInfo(
            id = "55555",
            realId = null,
            title = "Not in playlist",
            available = true
        )
        assertTrue(!isTrackInAny(track3), "track3 should not be in any playlist")
        assertEquals(0, getCount(track3), "track3 count should be 0")
    }

    @Test
    fun testYandexPlaylistRenameResponseParsing() {
        val rawJson = """{"owner":{"uid":23858391,"login":"audizx","name":"Artem","sex":"unknown","verified":false},"playlistUuid":"d8619525-d9e4-4aea-aebe-669579b9972d","available":true,"uid":23858391,"kind":1000,"title":"Electronic1","revision":21,"snapshot":25,"trackCount":14,"visibility":"public","collective":false,"created":"2026-09-26T05:55:13+00:00","modified":"2026-09-30T10:02:56+00:00","isBanner":false,"isPremiere":false,"durationMs":4000600,"cover":{"type":"mosaic","itemsUri":["avatars.yandex.net/get-music-content/5878680/38032d94.a.5287888-4/%%","avatars.yandex.net/get-music-content/4382806/28556188.a.13540795-1/%%","avatars.yandex.net/get-music-content/42108/6cbca21b.a.406471-1/%%","avatars.yandex.net/get-music-content/19035207/01dde9f5.a.43291110-1/%%"],"custom":false},"ogImage":"avatars.yandex.net/get-music-content/5878680/38032d94.a.5287888-4/%%"}"""

        val json = kotlinx.serialization.json.Json { ignoreUnknownKeys = true; coerceInputValues = true }
        val root = json.parseToJsonElement(rawJson).let { it as kotlinx.serialization.json.JsonObject }
        val obj = (root["result"] as? kotlinx.serialization.json.JsonObject) ?: root

        val pKind = obj["kind"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() } ?: 1000L
        val pTitle = obj["title"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content } ?: ""
        val uuid = obj["playlistUuid"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
        val coverObj = obj["cover"] as? kotlinx.serialization.json.JsonObject
        val coverUri = (coverObj?.get("uri") as? kotlinx.serialization.json.JsonPrimitive)?.content
            ?: (coverObj?.get("itemsUri") as? kotlinx.serialization.json.JsonArray)?.firstOrNull()?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content }
            ?: (obj["ogImage"] as? kotlinx.serialization.json.JsonPrimitive)?.content
        val revision = obj["revision"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() } ?: 0
        val trackCount = obj["trackCount"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toIntOrNull() } ?: 0
        val pUid = obj["uid"]?.let { (it as? kotlinx.serialization.json.JsonPrimitive)?.content?.toLongOrNull() } ?: 0L

        val playlistInfo = io.github.audiz.models.PlaylistInfo(
            uid = pUid,
            title = pTitle,
            trackCount = trackCount,
            kind = pKind,
            playlistUuid = uuid,
            coverUri = coverUri,
            revision = revision
        )

        assertEquals("Electronic1", playlistInfo.title)
        assertEquals(1000L, playlistInfo.kind)
        assertEquals(23858391L, playlistInfo.uid)
        assertEquals(21, playlistInfo.revision)
        assertEquals(14, playlistInfo.trackCount)
        assertEquals("d8619525-d9e4-4aea-aebe-669579b9972d", playlistInfo.playlistUuid)
        assertEquals("avatars.yandex.net/get-music-content/5878680/38032d94.a.5287888-4/%%", playlistInfo.coverUri)
    }

    @Test
    fun testLocalCoverExtractionAndUrls() {
        val tempDir = java.nio.file.Files.createTempDirectory("cover_test").toFile()
        try {
            val audioFile = File(tempDir, "Artist - Song.mp3")
            audioFile.writeBytes(byteArrayOf(0xFF.toByte(), 0xFB.toByte(), 0x90.toByte(), 0x44.toByte()))
            val coverFile = File(tempDir, "cover.jpg")
            val fakeJpeg = byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(), 0x00, 0x10)
            coverFile.writeBytes(fakeJpeg)

            val loadedBytes = loadLocalCoverBytes(audioFile.absolutePath)
            assertTrue(loadedBytes != null, "Cover bytes should be found via folder fallback")
            assertEquals(fakeJpeg.size, loadedBytes.size)

            val coverUrl = getLocalCoverArtUrl(audioFile.absolutePath)
            assertTrue(coverUrl != null && coverUrl.startsWith("file://"), "Cover URL should be file://")
            assertTrue(coverUrl.contains("cover.jpg"))

            val formatted = io.github.audiz.ui.CoverImageLoader.formatCoverUrl("local:${audioFile.absolutePath}")
            assertTrue(formatted != null && formatted.startsWith("file://"), "Formatted URL should not have https:// for local files")

            val apicTag = java.io.ByteArrayOutputStream()
            apicTag.write(byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0))
            val apicPayload = java.io.ByteArrayOutputStream()
            apicPayload.write(0) // encoding ISO-8859-1
            apicPayload.write("image/jpeg\u0000".toByteArray())
            apicPayload.write(3) // picture type: front cover
            apicPayload.write("Cover\u0000".toByteArray())
            apicPayload.write(fakeJpeg)
            val payloadBytes = apicPayload.toByteArray()
            val frameSize = payloadBytes.size

            val tagPayload = java.io.ByteArrayOutputStream()
            tagPayload.write("APIC".toByteArray())
            tagPayload.write(byteArrayOf(
                ((frameSize ushr 24) and 0xFF).toByte(),
                ((frameSize ushr 16) and 0xFF).toByte(),
                ((frameSize ushr 8) and 0xFF).toByte(),
                (frameSize and 0xFF).toByte()
            ))
            tagPayload.write(byteArrayOf(0, 0))
            tagPayload.write(payloadBytes)
            val tagBytes = tagPayload.toByteArray()

            val s0 = (tagBytes.size shr 21) and 0x7F
            val s1 = (tagBytes.size shr 14) and 0x7F
            val s2 = (tagBytes.size shr 7) and 0x7F
            val s3 = tagBytes.size and 0x7F
            apicTag.write(byteArrayOf(s0.toByte(), s1.toByte(), s2.toByte(), s3.toByte()))
            apicTag.write(tagBytes)

            val mp3WithCover = File(tempDir, "Embedded.mp3")
            mp3WithCover.writeBytes(apicTag.toByteArray() + byteArrayOf(0xFF.toByte(), 0xFB.toByte()))

            val extractedEmbedded = io.github.audiz.util.AudioHeaderParser.extractCoverArtBytes(mp3WithCover)
            assertTrue(extractedEmbedded != null, "Embedded cover should be extracted from ID3v2 APIC")
            assertEquals(fakeJpeg.size, extractedEmbedded.size)
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testDeleteTrackFileVariants() {
        val tempDir = java.nio.file.Files.createTempDirectory("delete_test").toFile()
        try {
            val artistDir = File(tempDir, "Artist Name")
            artistDir.mkdirs()

            val file1 = File(artistDir, "Artist Name — Song One.mp3")
            file1.writeBytes("dummy".toByteArray())
            assertTrue(file1.exists())
            val del1 = deleteTrackFile(tempDir.absolutePath, "Artist Name", "Song One", "local:${file1.absolutePath}")
            assertTrue(del1, "Should delete with local: prefix")
            assertTrue(!file1.exists(), "File1 should be deleted")

            // 2. Delete with hyphen in filename and null localFilePath (fallback search)
            artistDir.mkdirs()
            val file2 = File(artistDir, "Artist Name - Song Two.mp3")
            file2.writeBytes("dummy".toByteArray())
            assertTrue(file2.exists())
            val del2 = deleteTrackFile(tempDir.absolutePath, "Artist Name", "Song Two", null)
            assertTrue(del2, "Should delete hyphen file via search")
            assertTrue(!file2.exists(), "File2 should be deleted")

            // 3. Delete in HQ folder without explicit localFilePath
            val hqDir = File(tempDir, "HQ/Artist Name")
            hqDir.mkdirs()
            val file3 = File(hqDir, "Artist Name — Song Three.flac")
            file3.writeBytes("dummy".toByteArray())
            assertTrue(file3.exists())
            val del3 = deleteTrackFile(tempDir.absolutePath, "Artist Name", "Song Three", null)
            assertTrue(del3, "Should delete HQ track via search")
            assertTrue(!file3.exists(), "File3 should be deleted")
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testResolveLocalPathCrossPlatformAndFast() {
        val originalStoragePath = loadMusicStoragePath()
        val tempDir = File.createTempFile("music_resolve_test", "").apply {
            delete()
            mkdirs()
        }
        try {
            saveMusicStoragePath(tempDir.absolutePath)
            val artistDir = File(tempDir, "The Beatles")
            artistDir.mkdirs()
            val trackFile = File(artistDir, "Yesterday.mp3")
            trackFile.writeBytes("dummy audio".toByteArray())

            // 1. Cross-platform Unix path on Windows format or vice-versa
            val linuxPath = "/home/user/Music/The Beatles/Yesterday.mp3"
            val resolvedLinux = resolveLocalPath(linuxPath)
            assertEquals(trackFile.absolutePath, resolvedLinux, "Should resolve Linux path to local file")

            val windowsPath = "C:\\Users\\user\\Music\\The Beatles\\Yesterday.mp3"
            val resolvedWindows = resolveLocalPath(windowsPath)
            assertEquals(trackFile.absolutePath, resolvedWindows, "Should resolve Windows path to local file")

            val webmTrack = File(artistDir, "Here Comes The Sun.webm")
            webmTrack.writeBytes("dummy webm".toByteArray())
            val staleMp3Path = "/home/user/Music/The Beatles/Here Comes The Sun.mp3"
            assertEquals(webmTrack.absolutePath, resolveLocalPath(staleMp3Path))

            // 2. Non-existent file should return quickly without error
            val nonExistent = "/some/remote/path/Unknown Artist/NonExistent.mp3"
            val t0 = System.currentTimeMillis()
            val resolvedNonExistent = resolveLocalPath(nonExistent)
            val duration = System.currentTimeMillis() - t0
            assertTrue(duration < 200, "Resolution of non-existent file should take < 200ms, took $duration ms")
            assertEquals(File(nonExistent).absolutePath, resolvedNonExistent)
        } finally {
            if (originalStoragePath != null) {
                saveMusicStoragePath(originalStoragePath)
            } else {
                try {
                    java.util.prefs.Preferences.userRoot().node("MusicDownloader").remove("music_storage_path")
                    java.util.prefs.Preferences.userRoot().node("MusicDownloader").flush()
                } catch (_: Throwable) {}
            }
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun testLoadLocalPlaylistsStrictDeduplication() {
        val originalStoragePath = loadMusicStoragePath()
        val tempDir = File.createTempFile("music_dedup_test", "").apply {
            delete()
            mkdirs()
        }
        try {
            saveMusicStoragePath(tempDir.absolutePath)
            val artistDir = File(tempDir, "Pink Floyd")
            artistDir.mkdirs()
            val songFile = File(artistDir, "Comfortably Numb.mp3")
            songFile.writeBytes("dummy".toByteArray())

            // 3 paths for the same file in different cross-platform formats
            val path1 = songFile.absolutePath
            val path2 = "/home/other/Music/Pink Floyd/Comfortably Numb.mp3"
            val path3 = "C:\\Music\\Pink Floyd\\Comfortably Numb.mp3"

            val playlist = io.github.audiz.models.LocalPlaylist(
                id = "pl-dedup",
                title = "Rock Legends",
                description = "",
                createdAt = 1000L,
                updatedAt = 1000L,
                trackPaths = listOf(path1, path2, path3)
            )
            saveLocalPlaylists(tempDir.absolutePath, listOf(playlist))

            val loaded = loadLocalPlaylists(tempDir.absolutePath)
            assertEquals(1, loaded.size)
            assertEquals(1, loaded[0].trackPaths.size, "Duplicate entries across platforms must be deduplicated to 1 track")
            assertEquals(songFile.absolutePath, loaded[0].trackPaths[0])
        } finally {
            if (originalStoragePath != null) {
                saveMusicStoragePath(originalStoragePath)
            } else {
                try {
                    java.util.prefs.Preferences.userRoot().node("MusicDownloader").remove("music_storage_path")
                    java.util.prefs.Preferences.userRoot().node("MusicDownloader").flush()
                } catch (_: Throwable) {}
            }
            tempDir.deleteRecursively()
        }
    }
}


