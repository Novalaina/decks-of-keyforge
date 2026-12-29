package coraythan.keyswap.users

import coraythan.keyswap.auctions.DeckListingRepo
import coraythan.keyswap.config.BadRequestException
import coraythan.keyswap.config.UnauthorizedException
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.security.createPasswordEncoder
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.core.context.SecurityContextHolder
import java.util.UUID

class PasswordChangeTest {
    private val userRepo = Mockito.mock(KeyUserRepo::class.java)
    private val encoder = createPasswordEncoder()
    private val user = KeyUser(
        id = UUID.randomUUID(),
        username = "password-test",
        email = "password-test@example.com",
        password = encoder.encode("current-password"),
        type = UserType.USER,
        allowUsersToSeeDeckOwnership = false,
        currencySymbol = "$",
        lastVersionSeen = null,
    )
    private val service = KeyUserService(
        userRepo,
        CurrentUserService(userRepo, encoder),
        encoder,
        Mockito.mock(PasswordResetCodeService::class.java),
        Mockito.mock(DeckListingRepo::class.java),
        Mockito.mock(DeckRepo::class.java),
        Mockito.mock(KeyUserSearchProjectionRepo::class.java),
    )

    @BeforeEach
    fun signIn() {
        SecurityContextHolder.getContext().authentication =
            UsernamePasswordAuthenticationToken(user.email, null)
        Mockito.`when`(userRepo.findByEmail(user.email)).thenReturn(user)
        Mockito.`when`(
            userRepo.replacePasswordHash(
                Mockito.eq(user.email) ?: "",
                Mockito.eq(user.password!!) ?: "",
                Mockito.anyString() ?: "",
            )
        ).thenReturn(1)
    }

    @AfterEach
    fun clearAuthentication() {
        SecurityContextHolder.clearContext()
    }

    @Test
    fun `changes only the authenticated user's password and stores a hash`() {
        service.changePassword("current-password", "12345678")

        val replacement = passwordReplacements().single()
        assertEquals(user.email, replacement.email)
        assertEquals(user.password, replacement.currentHash)
        assertNotEquals("12345678", replacement.newHash)
        assertTrue(replacement.newHash.startsWith("{argon2}"))
        assertTrue(encoder.matches("12345678", replacement.newHash))
        assertFalse(encoder.matches("current-password", replacement.newHash))
        assertTrue(savedUsers().isEmpty())
    }

    @Test
    fun `preserves whitespace in the new password`() {
        service.changePassword("current-password", " new-password ")
        val password = passwordReplacements().single().newHash
        assertTrue(encoder.matches(" new-password ", password))
        assertFalse(encoder.matches("new-password", password))
    }

    @Test
    fun `rejects incorrect current passwords without saving`() {
        assertThrows(UnauthorizedException::class.java) {
            service.changePassword("wrong-password", "new-password")
        }
        assertTrue(passwordReplacements().isEmpty())
        assertTrue(savedUsers().isEmpty())
    }

    @Test
    fun `rejects passwords shorter than eight characters without saving`() {
        assertThrows(BadRequestException::class.java) {
            service.changePassword("current-password", "1234567")
        }
        assertTrue(passwordReplacements().isEmpty())
        assertTrue(savedUsers().isEmpty())
    }

    @Test
    fun `requires an authenticated account`() {
        SecurityContextHolder.clearContext()
        assertThrows(UnauthorizedException::class.java) {
            service.changePassword("current-password", "new-password")
        }
        assertTrue(passwordReplacements().isEmpty())
        assertTrue(savedUsers().isEmpty())
    }

    @Test
    fun `does not overwrite a password changed after it was verified`() {
        Mockito.`when`(
            userRepo.replacePasswordHash(
                Mockito.eq(user.email) ?: "",
                Mockito.eq(user.password!!) ?: "",
                Mockito.anyString() ?: "",
            )
        ).thenReturn(0)

        assertThrows(BadRequestException::class.java) {
            service.changePassword("current-password", "new-password")
        }
        assertEquals(1, passwordReplacements().size)
        assertTrue(savedUsers().isEmpty())
    }

    private data class PasswordReplacement(val email: String, val currentHash: String, val newHash: String)

    private fun passwordReplacements() = Mockito.mockingDetails(userRepo).invocations
        .filter { it.method.name == "replacePasswordHash" }
        .map { PasswordReplacement(it.getArgument(0), it.getArgument(1), it.getArgument(2)) }

    private fun savedUsers() = Mockito.mockingDetails(userRepo).invocations
        .filter { it.method.name == "save" }
        .map { it.getArgument<KeyUser>(0) }
}
