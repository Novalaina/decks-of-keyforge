package coraythan.keyswap.security

import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.password.DelegatingPasswordEncoder
import org.springframework.security.crypto.password.PasswordEncoder

private const val CURRENT_ENCODING_ID = "argon2"

/**
 * New passwords are hashed with Argon2id and stored as `{argon2}$argon2id$...`.
 *
 * Passwords stored before this was introduced are bare bcrypt hashes (`$2a$10$...`) with no `{id}` prefix.
 * They keep verifying through the bcrypt fallback. On each successful login [upgradeEncoding][PasswordEncoder.upgradeEncoding]
 * flags any bcrypt hash, or any Argon2 hash with less memory or fewer iterations than configured here, and
 * `UserDetailsServiceImpl.updatePassword` replaces it with a fresh Argon2id hash. Raising the settings below
 * therefore migrates users gradually, as they log in.
 */
fun createPasswordEncoder(): PasswordEncoder {
    val encoders = mapOf<String, PasswordEncoder>(
        CURRENT_ENCODING_ID to Argon2PasswordEncoder(
            16,
            32,
            1,
            // Above the OWASP minimum (19 MiB / 2 iterations). The memory and iteration settings match
            // RFC 9106's memory-constrained recommendation, but use one lane instead of four because
            // BouncyCastle computes lanes sequentially.
            64 * 1024,
            3,
        ),
        "bcrypt" to BCryptPasswordEncoder(),
    )
    return DelegatingPasswordEncoder(CURRENT_ENCODING_ID, encoders).also {
        it.setDefaultPasswordEncoderForMatches(BCryptPasswordEncoder())
    }
}
