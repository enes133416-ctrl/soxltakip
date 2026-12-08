package com.soxltakip.web

import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object PasswordHasher {
    private const val ITER = 20_000

    fun hash(password: String): String {
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val h = pbkdf2(password, salt, ITER)
        val enc = Base64.getEncoder()
        return "pbkdf2\$$ITER\$${enc.encodeToString(salt)}\$${enc.encodeToString(h)}"
    }

    fun verify(password: String, stored: String): Boolean {
        val parts = stored.split('$')
        if (parts.size != 4 || parts[0] != "pbkdf2") return false
        val dec = Base64.getDecoder()
        val iter = parts[1].toIntOrNull() ?: return false
        val salt = dec.decode(parts[2])
        val expected = dec.decode(parts[3])
        val got = pbkdf2(password, salt, iter)
        if (got.size != expected.size) return false
        var diff = 0
        for (i in got.indices) diff = diff or (got[i].toInt() xor expected[i].toInt())
        return diff == 0
    }

    private fun pbkdf2(password: String, salt: ByteArray, iter: Int): ByteArray {
        val spec = PBEKeySpec(password.toCharArray(), salt, iter, 256)
        return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
    }
}

/** Basit oturum yönetimi: şifre doğrulanınca rastgele çerez belirteci verilir (30 gün). */
class AuthManager(private val store: AuthStore, private val now: () -> Long = System::currentTimeMillis) {
    private val sessions = ConcurrentHashMap<String, Long>(store.loadSessions())
    private var failCount = 0
    private var lockedUntil = 0L
    private val rnd = SecureRandom()

    companion object {
        const val COOKIE = "sid"
        const val TTL_MS = 30L * 24 * 3600 * 1000
    }

    sealed class LoginResult {
        data class Ok(val token: String) : LoginResult()
        object Wrong : LoginResult()
        data class Locked(val seconds: Long) : LoginResult()
        object NoPassword : LoginResult()
    }

    @Synchronized
    fun login(password: String): LoginResult {
        val t = now()
        if (t < lockedUntil) return LoginResult.Locked((lockedUntil - t) / 1000 + 1)
        val stored = store.passwordHash() ?: return LoginResult.NoPassword
        if (!PasswordHasher.verify(password, stored)) {
            failCount++
            if (failCount >= 5) { lockedUntil = t + 30_000; failCount = 0 }
            return LoginResult.Wrong
        }
        failCount = 0
        val bytes = ByteArray(24).also { rnd.nextBytes(it) }
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
        sessions[token] = t + TTL_MS
        sessions.entries.removeIf { it.value < t }
        store.saveSessions(HashMap(sessions))
        return LoginResult.Ok(token)
    }

    fun check(token: String?): Boolean {
        if (token == null) return false
        val exp = sessions[token] ?: return false
        if (exp < now()) { sessions.remove(token); return false }
        return true
    }

    fun logout(token: String?) {
        if (token == null) return
        sessions.remove(token)
        store.saveSessions(HashMap(sessions))
    }

    /** Şifre değişince tüm oturumları kapat. */
    fun clearAll() {
        sessions.clear()
        store.saveSessions(emptyMap())
    }
}
