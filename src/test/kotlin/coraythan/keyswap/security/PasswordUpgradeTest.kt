package coraythan.keyswap.security

import coraythan.keyswap.auctions.DeckListingRepo
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.users.CurrentUserService
import coraythan.keyswap.users.KeyUser
import coraythan.keyswap.users.KeyUserRepo
import coraythan.keyswap.users.KeyUserSearchProjectionRepo
import coraythan.keyswap.users.KeyUserService
import coraythan.keyswap.users.PasswordResetCodeService
import coraythan.keyswap.users.UserType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito
import org.springframework.security.authentication.BadCredentialsException
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken
import org.springframework.security.authentication.dao.DaoAuthenticationProvider
import org.springframework.security.crypto.argon2.Argon2PasswordEncoder
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder
import java.util.UUID

class PasswordUpgradeTest {
    private val encoder = createPasswordEncoder()
    private val legacyHash = BCryptPasswordEncoder().encode("legacy-password")
    private val userRepo = Mockito.mock(KeyUserRepo::class.java)
    private val userService = KeyUserService(
        userRepo,
        CurrentUserService(userRepo, encoder),
        encoder,
        Mockito.mock(PasswordResetCodeService::class.java),
        Mockito.mock(DeckListingRepo::class.java),
        Mockito.mock(DeckRepo::class.java),
        Mockito.mock(KeyUserSearchProjectionRepo::class.java),
    )
    private val userDetailsService = UserDetailsServiceImpl(userService)
    private val provider = DaoAuthenticationProvider().also {
        it.setUserDetailsService(userDetailsService)
        it.setPasswordEncoder(encoder)
        it.setUserDetailsPasswordService(userDetailsService)
    }

    @BeforeEach
    fun stubSuccessfulReplacement() = stubReplacementResult(1)

    private fun stubReplacementResult(rowsUpdated: Int) {
        Mockito.`when`(
            userRepo.replacePasswordHash(Mockito.anyString() ?: "", Mockito.anyString() ?: "", Mockito.anyString() ?: "")
        ).thenReturn(rowsUpdated)
    }

    private fun userWith(password: String) = KeyUser(
        id = UUID.randomUUID(),
        username = "upgrade-test",
        email = "upgrade-test@example.com",
        password = password,
        type = UserType.USER,
        allowUsersToSeeDeckOwnership = false,
        currencySymbol = "$",
        lastVersionSeen = null,
    ).also { Mockito.`when`(userRepo.findByEmailIgnoreCase(it.email)).thenReturn(it) }

    private fun login(email: String, password: String) =
        provider.authenticate(UsernamePasswordAuthenticationToken(email, password))

    private fun upgrades() = Mockito.mockingDetails(userRepo).invocations
        .filter { it.method.name == "replacePasswordHash" }

    @Test
    fun `legacy bcrypt hashes are flagged for upgrade but current argon2 hashes are not`() {
        assertTrue(encoder.upgradeEncoding(legacyHash))
        assertFalse(encoder.upgradeEncoding(encoder.encode("current")))
    }

    @Test
    fun `argon2 hashes with weaker settings than configured are flagged for upgrade`() {
        val weakerMemory = "{argon2}" + Argon2PasswordEncoder(16, 32, 1, 19 * 1024, 3).encode("pw")
        val weakerIterations = "{argon2}" + Argon2PasswordEncoder(16, 32, 1, 64 * 1024, 2).encode("pw")

        assertTrue(encoder.upgradeEncoding(weakerMemory))
        assertTrue(encoder.upgradeEncoding(weakerIterations))
        assertTrue(encoder.matches("pw", weakerMemory))
    }

    @Test
    fun `logging in with a legacy hash rehashes the password with argon2`() {
        val user = userWith(legacyHash)

        val authentication = login(user.email, "legacy-password")

        assertTrue(authentication.isAuthenticated)
        val upgrade = upgrades().single().arguments
        assertEquals(user.email, upgrade[0])
        assertEquals(legacyHash, upgrade[1], "Update must be guarded by the hash that was verified")
        val newHash = upgrade[2] as String
        assertTrue(newHash.startsWith("{argon2}\$argon2id\$"))
        assertTrue(encoder.matches("legacy-password", newHash))
        assertFalse(encoder.matches("wrong-password", newHash))
    }

    @Test
    fun `login is rejected if the password changed before the upgrade was saved`() {
        val user = userWith(legacyHash)
        stubReplacementResult(0)

        assertThrows(BadCredentialsException::class.java) { login(user.email, "legacy-password") }
    }

    @Test
    fun `a failed login does not touch the stored hash`() {
        val user = userWith(legacyHash)

        assertThrows(BadCredentialsException::class.java) { login(user.email, "wrong-password") }

        assertTrue(upgrades().isEmpty())
    }

    @Test
    fun `logging in with an up to date hash does not rewrite it`() {
        val user = userWith(encoder.encode("current-password")!!)

        login(user.email, "current-password")

        assertTrue(upgrades().isEmpty())
    }

    @Test
    fun `an upgraded hash keeps working for the next login`() {
        val user = userWith(legacyHash)
        login(user.email, "legacy-password")
        val newHash = upgrades().single().arguments[2] as String

        val next = userWith(newHash)
        Mockito.reset(userRepo)
        Mockito.`when`(userRepo.findByEmailIgnoreCase(next.email)).thenReturn(next)

        assertTrue(login(next.email, "legacy-password").isAuthenticated)
        assertTrue(upgrades().isEmpty())
    }
}
