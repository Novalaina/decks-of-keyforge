package coraythan.keyswap.security

import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.util.Base64

class PasswordEncodingTest {
    private val encoder = createPasswordEncoder()

    @Test
    fun `existing unprefixed bcrypt hashes still verify`() {
        // Hash from scripts/dev-db-slim-script.sql, generated before argon2 was introduced. The password is "password".
        val legacyHash = "\$2a\$10\$N3UlNyYNgndwUQgYos1hq.jwIL.K4utk14pYtZki2Otc3Ii7WdvuW"

        assertTrue(encoder.matches("password", legacyHash))
        assertFalse(encoder.matches("Password", legacyHash))
    }

    @Test
    fun `hashes created by the previous bcrypt encoder still verify`() {
        val legacyHash = BCryptPasswordEncoder().encode("legacy-password")
        assertTrue(legacyHash.startsWith("\$2a\$10\$"))

        assertTrue(encoder.matches("legacy-password", legacyHash))
        assertFalse(encoder.matches("wrong-password", legacyHash))
    }

    @Test
    fun `new passwords are hashed with argon2id`() {
        val hash = encoder.encode("new-password")

        assertTrue(hash!!.startsWith("{argon2}\$argon2id\$"))
        assertTrue(hash.length <= 255, "Hash must fit the 255 character password column")
        assertTrue(encoder.matches("new-password", hash))
        assertFalse(encoder.matches("wrong-password", hash))
    }

    @Test
    fun `every hash gets its own random 16 byte salt`() {
        val hashes = (1..20).map { encoder.encode("same-password")!! }

        // {argon2}$argon2id$v=19$m=...,t=...,p=...$<salt>$<hash>
        val salts = hashes.map { it.split("$")[4] }

        assertEquals(20, salts.toSet().size, "Salts must never repeat")
        assertEquals(20, hashes.toSet().size, "Same password must never produce the same hash")
        salts.forEach { assertEquals(16, Base64.getDecoder().decode(it).size) }
    }

    @Test
    fun `new bcrypt hashes would also be salted per password`() {
        val bcrypt = BCryptPasswordEncoder()
        val salts = (1..5).map { bcrypt.encode("same-password").substring(7, 29) }

        assertEquals(5, salts.toSet().size)
    }
}
