package coraythan.keyswap.publicapis

import coraythan.keyswap.alliancedecks.AllianceDeckRepo
import coraythan.keyswap.alliancedecks.OwnedAllianceDeckRepo
import coraythan.keyswap.cards.dokcards.DokCardCacheService
import coraythan.keyswap.config.UnauthorizedException
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.keyforgeevents.tournaments.TournamentService
import coraythan.keyswap.sasupdate.SasVersionService
import coraythan.keyswap.stats.StatsService
import coraythan.keyswap.userdeck.FavoritedDeckRepo
import coraythan.keyswap.userdeck.FunnyDeckRepo
import coraythan.keyswap.userdeck.OwnedDeckPageableRepo
import coraythan.keyswap.userdeck.OwnedDeckRepo
import coraythan.keyswap.userdeck.UserDeckRepo
import coraythan.keyswap.users.CurrentUserService
import coraythan.keyswap.users.KeyUser
import coraythan.keyswap.users.KeyUserRepo
import coraythan.keyswap.users.UserType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.security.MessageDigest
import java.util.Base64
import java.util.HexFormat
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class PublicApiKeyTest {
    private val hmacSecret = ByteArray(32) { it.toByte() }
    private val encodedHmacSecret = Base64.getEncoder().encodeToString(hmacSecret)
    private val users = mock(KeyUserRepo::class.java)
    private val currentUser = mock(CurrentUserService::class.java)
    private val decks = mock(DeckRepo::class.java)
    private val stats = mock(StatsService::class.java)
    private val cards = mock(DokCardCacheService::class.java)
    private val user = KeyUser(
        id = UUID.randomUUID(),
        username = "api-key-test",
        email = "api-key-test@example.com",
        password = null,
        type = UserType.USER,
        allowUsersToSeeDeckOwnership = false,
        currencySymbol = "$",
        lastVersionSeen = null,
    )
    private val service = serviceWithSecret(encodedHmacSecret)
    private val endpoints = PublicApiEndpoints(
        service, stats, cards, currentUser, mock(TournamentService::class.java), mock(SasVersionService::class.java),
    )
    private var storedHash: String? = null

    @BeforeEach
    fun stubKeyStorage() {
        `when`(currentUser.loggedInUserOrUnauthorized()).thenReturn(user)
        `when`(users.replaceApiKeyHash(eq(user.id) ?: user.id, anyString())).thenAnswer {
            storedHash = it.getArgument(1)
            1
        }
        `when`(users.findByApiKeyHash(anyString())).thenAnswer {
            val hash = it.getArgument<String>(0)
            if (hash == storedHash) user.copy(apiKeyHash = hash) else null
        }
    }

    @Test
    fun `issues a random token and stores only its keyed HMAC-SHA-256 hash`() {
        val key = service.generateApiKey()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(hmacSecret, "HmacSHA256")) }
        val hmac = HexFormat.of().formatHex(mac.doFinal(key.toByteArray()))
        val unkeyedSha256 = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(key.toByteArray()))

        assertEquals(32, Base64.getUrlDecoder().decode(key).size)
        assertEquals(hmac, storedHash)
        assertNotEquals(unkeyedSha256, storedHash)
        assertEquals(user.id, service.userForApiKey(key).id)
        assertThrows(UnauthorizedException::class.java) { service.userForApiKey(hmac) }
    }

    @Test
    fun `keys do not verify under a different server secret`() {
        val key = service.generateApiKey()
        val otherSecret = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 1).toByte() })

        assertThrows(UnauthorizedException::class.java) { serviceWithSecret(otherSecret).userForApiKey(key) }
    }

    @Test
    fun `refuses to start with a missing, malformed, or short secret`() {
        listOf("", "not base64!", Base64.getEncoder().encodeToString(ByteArray(31))).forEach { secret ->
            assertThrows(IllegalStateException::class.java) { serviceWithSecret(secret) }
        }
    }

    private fun serviceWithSecret(secret: String) = PublicApiService(
        currentUser, users, decks, mock(AllianceDeckRepo::class.java), stats,
        mock(UserDeckRepo::class.java), mock(OwnedDeckRepo::class.java), mock(OwnedDeckPageableRepo::class.java),
        mock(OwnedAllianceDeckRepo::class.java), mock(FavoritedDeckRepo::class.java), mock(FunnyDeckRepo::class.java), cards,
        secret,
    )

    @Test
    fun `rotation immediately rejects a previously used key`() {
        val deckId = UUID.randomUUID().toString()
        val firstKey = service.generateApiKey()
        endpoints.findDeckSimple3(firstKey, deckId)

        val replacement = service.generateApiKey()

        assertNotEquals(firstKey, replacement)
        assertThrows(UnauthorizedException::class.java) { endpoints.findDeckSimple3(firstKey, deckId) }
        endpoints.findDeckSimple3(replacement, deckId)
        verify(decks, times(2)).findByKeyforgeId(deckId)
    }
}
