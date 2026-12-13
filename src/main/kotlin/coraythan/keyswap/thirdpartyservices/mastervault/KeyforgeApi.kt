package coraythan.keyswap.thirdpartyservices.mastervault

import com.fasterxml.jackson.annotation.JsonIgnoreProperties
import org.slf4j.LoggerFactory
import org.springframework.http.HttpEntity
import org.springframework.http.HttpHeaders
import org.springframework.http.HttpMethod
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestTemplate

data class KeyForgeDeckResponse(
    val deck: KeyForgeDeckDto? = null,
    val error: String? = null
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class KeyForgeDecksPageDto(
    val count: Int,
    val data: List<KeyForgeDeck>,
    val _linked: KeyForgeDeckLinksFullCards

)

@JsonIgnoreProperties(ignoreUnknown = true)
data class KeyForgeDeckLinks(
    val houses: List<String>?,
    val cards: List<String>?
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class KeyForgeDeckLinksFullCards(
    val houses: Set<KeyForgeHouse>? = null,
    val cards: List<KeyForgeCard>? = null,
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class KeyForgeDeckDto(
    val data: KeyForgeDeck,
    val _linked: KeyForgeDeckLinksFullCards = KeyForgeDeckLinksFullCards(),
)

@JsonIgnoreProperties(ignoreUnknown = true)
data class KeyForgeHouse(
    val id: String,
    val name: String,
    val image: String
)

const val keyforgeApiDeckPageSize = 10

@Service
class KeyforgeApi(
    private val restTemplate: RestTemplate,
) {

    private val log = LoggerFactory.getLogger(this::class.java)
    private val mvProxyBaseUrl = "http://mvproxy.us-west-2.elasticbeanstalk.com/api/master-vault"
//    private val mvProxyBaseUrl = "http://localhost:5001/api/master-vault"

    fun findDecksRequestUrl(
        page: Int,
        ordering: String = "date",
        pageSize: Int = keyforgeApiDeckPageSize,
        expansion: Int? = null,
        withCards: Boolean = false
    ): String {
        return "?page=$page&page_size=$pageSize&ordering=$ordering" +
                (if (expansion == null) "" else "&expansion=$expansion") +
                (if (withCards) "&links=cards" else "")
    }

    /**
     * Only allows us to see the most recent 50 decks ever. No reason to page when you can just get one page of 50.
     */
    fun findRecentDecks(): List<String> {
        val url = "https://www.keyforgegame.com/api/decks/explore/?page=1&page_size=50"

        try {
            val recentDecks = restTemplate.exchange(
                url,
                HttpMethod.GET,
                HttpEntity<Any?>(null, HttpHeaders().let {
                    it.set("cache-control", "no-cache")
                    it.set("user-agent", "SpringBootRequest")
                    it
                }),
                KeyForgeExploreDecksResponse::class.java
            )
            return recentDecks.body?.data?.map { it.id } ?: throw RuntimeException("Null response from explore decks.")
        } catch (e: Exception) {
            log.warn("Exception ${e.message} when requesting explore decks.")
            throw e
        }
    }

    /**
     * This one doesn't work until we get API keys
     * Null implies no decks available.
     */
    fun findDecks(
        page: Int,
        ordering: String = "date",
        pageSize: Int = keyforgeApiDeckPageSize,
        expansion: Int? = null,
        withCards: Boolean = false
    ): KeyForgeDecksPageDto? {
        val url = findDecksRequestUrl(page, ordering, pageSize, expansion, withCards)
        return keyforgeGetRequest(KeyForgeDecksPageDto::class.java, url)
    }

    fun findDeckToImport(deckId: String): KeyForgeDeckResponse? {
        return restTemplate.getForObject(
            "$mvProxyBaseUrl/decks/$deckId",
            KeyForgeDeckResponse::class.java
        )
    }

    fun findDeck(deckId: String, withCards: Boolean = true): KeyForgeDeckDto? {
        return keyforgeGetRequest(
            KeyForgeDeckDto::class.java,
            "/$deckId${if (withCards) "/?links=cards" else ""}"
        )
    }

    private fun <T> keyforgeGetRequest(returnType: Class<T>, url: String): T? {
        try {
            val decksEntity = restTemplate.exchange(
                "https://www.keyforgegame.com/api/decks/v2$url",
                HttpMethod.GET,
                HttpEntity<Any?>(null, HttpHeaders().let {
                    it.set("cache-control", "no-cache")
                    it.set("user-agent", "SpringBootRequest")
                    it
                }),
                returnType
            )
            return decksEntity.body
        } catch (e: HttpClientErrorException.NotFound) {
            // No results
            return null
        } catch (e: Exception) {
            log.warn("Exception ${e.message} when requesting decks with URL: $url")
            throw e
        }
    }
}
