package io.github.audiz.trnx

import java.security.MessageDigest

/** The browser may refresh a cookie while an API request is still in flight. */
internal class CloudSession(private val read: () -> String?) {
    @Volatile private var denied: ByteArray? = null

    fun active(): String? {
        val token = read() ?: return null
        val previous = denied ?: return token
        return token.takeUnless { previous.contentEquals(digest(it)) }
    }

    fun rejected(token: String) {
        if (token == read()) denied = digest(token)
    }

    fun verified(token: String) {
        check(token == read()) { "Аккаунт SoundCloud изменился. Проверьте вход ещё раз." }
        clear()
    }

    fun clear() { denied = null }

    private fun digest(token: String) = MessageDigest.getInstance("SHA-256").digest(token.encodeToByteArray())
}
