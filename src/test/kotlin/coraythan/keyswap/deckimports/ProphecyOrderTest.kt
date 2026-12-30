package coraythan.keyswap.deckimports

import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import coraythan.keyswap.House
import coraythan.keyswap.alliancedecks.AllianceDeck
import coraythan.keyswap.alliancedecks.AllianceDeckRepo
import coraythan.keyswap.alliancedecks.AllianceHouse
import coraythan.keyswap.cards.CardIds
import coraythan.keyswap.cards.CardRepo
import coraythan.keyswap.cards.CardService
import coraythan.keyswap.cards.CardType
import coraythan.keyswap.cards.TokenService
import coraythan.keyswap.cards.dokcards.DokCardCacheService
import coraythan.keyswap.cards.extrainfo.CardNumberSetPairOld
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.decks.DeckSasValuesSearchableRepo
import coraythan.keyswap.decks.DeckSasValuesUpdatableRepo
import coraythan.keyswap.decks.models.Deck
import coraythan.keyswap.expansions.Expansion
import coraythan.keyswap.sasupdate.SasVersionService
import coraythan.keyswap.synergies.testCard
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeCard
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeck
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeckDto
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeckLinks
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeckLinksFullCards
import coraythan.keyswap.users.KeyUser
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import org.mockito.ArgumentCaptor
import org.mockito.Mockito.*
import java.util.Optional

class ProphecyOrderTest {
    @ParameterizedTest
    @ValueSource(booleans = [true, false])
    fun `refresh applies provided Prophecy order but does not save when all overrides are missing`(withOrder: Boolean) {
        val mapper = jacksonObjectMapper()
        val cards = mock(CardRepo::class.java)
        val deckRepo = mock(DeckRepo::class.java)
        val alliances = mock(AllianceDeckRepo::class.java)
        val service = DeckCreationService(
            mock(CardService::class.java), deckRepo, mock(DeckSasValuesSearchableRepo::class.java),
            mock(DeckSasValuesUpdatableRepo::class.java), mapper, cards, mock(PostProcessDecksService::class.java),
            mock(DokCardCacheService::class.java), mock(SasVersionService::class.java), mock(TokenService::class.java),
            mock(ImportRefreshDeckIdRepo::class.java), alliances,
        )
        val expansion = Expansion.PROPHETIC_VISIONS.expansionNumber
        val houses = listOf(House.Dis, House.Logos, House.Sanctum)
        val linkedCards = houses.flatMapIndexed { index, house ->
            List(12) { mvCard(index * 12 + it, house) }
        } + listOf(
            mvCard(36, House.Prophecy, 2), mvCard(37, House.Prophecy, 0),
            mvCard(38, House.Prophecy), mvCard(39, House.Prophecy, 1),
        )
        linkedCards.forEach { `when`(cards.findById(it.id)).thenReturn(Optional.of(it.toCard()!!)) }
        val existing = Deck(keyforgeId = "source", name = "Source", expansion = expansion, id = 1)
        val staleAlliance = AllianceDeck(
            name = "Alliance",
            expansion = expansion,
            propheciesDeckId = existing.keyforgeId,
            cardIds = """{"cardIds":{"Dis":[{"expansion":$expansion,"cardNumber":"100"}],"Prophecy":[{"expansion":$expansion,"cardNumber":"36","sort":5}]}}""",
            discoverer = mock(KeyUser::class.java),
        )
        val otherSource = Deck(
            keyforgeId = "other-source",
            name = "Other source",
            expansion = expansion,
            id = 2,
            cardIds = mapper.writeValueAsString(CardIds.fromCards(List(12) {
                House.Logos to CardNumberSetPairOld(expansion, (200 + it).toString(), enhanced = it == 0)
            })),
        )
        `when`(deckRepo.findById(otherSource.id)).thenReturn(Optional.of(otherSource))
        val existingAlliance = staleAlliance.copy(allianceHouses = houses.map { house ->
            val source = if (house == House.Logos) otherSource else existing
            AllianceHouse(house, source.id, source.keyforgeId, source.name, staleAlliance)
        })
        `when`(alliances.findByPropheciesDeckId(existing.keyforgeId)).thenReturn(listOf(existingAlliance))
        val mvDeck = KeyForgeDeckDto(
            KeyForgeDeck(
                existing.keyforgeId, existing.name, expansion,
                _links = KeyForgeDeckLinks(houses.map { it.masterVaultValue }, linkedCards.map { it.id }),
            ),
            KeyForgeDeckLinksFullCards(cards = linkedCards.reversed().map {
                if (withOrder) it else it.copy(sort_override = null)
            }),
        )
        if (!withOrder) {
            val result = service.saveKeyForgeDeck(mvDeck, existing)

            assertEquals("Master Vault did not provide a Prophecy order for deck source.", result.error)
            verifyNoInteractions(deckRepo, alliances)
            return
        }

        lateinit var saved: Deck
        `when`(deckRepo.save(any(Deck::class.java) ?: existing)).thenAnswer {
            it.getArgument<Deck>(0).also { deck -> saved = deck }
        }

        assertEquals(1L, service.saveKeyForgeDeck(mvDeck, existing).id)

        val cardIds = mapper.readTree(saved.cardIds).get("cardIds")
        assertFalse(cardIds.get("Dis")[0].has("sort"))
        val prophecies = cardIds.get("Prophecy")
        assertEquals(listOf(2, 0, null, 1), prophecies.map { it.get("sort")?.intValue() })
        assertFalse(prophecies[2].has("sort"))
        val savedAlliance = ArgumentCaptor.forClass(AllianceDeck::class.java)
        verify(alliances).save(savedAlliance.capture() ?: existingAlliance)
        val allianceCards = mapper.readTree(savedAlliance.value.cardIds).get("cardIds")
        assertEquals(existingAlliance.id, savedAlliance.value.id)
        assertEquals(cardIds.get("Dis"), allianceCards.get("Dis"))
        assertEquals(cardIds.get("Sanctum"), allianceCards.get("Sanctum"))
        assertEquals(mapper.readTree(otherSource.cardIds).get("cardIds").get("Logos"), allianceCards.get("Logos"))
        assertEquals(prophecies, allianceCards.get("Prophecy"))
    }

    @Test
    fun `prophecies display by override with unranked cards last`() {
        val prophecies = listOf("A" to 2, "D" to null, "C" to 0, "B" to null)
            .map { (name, sort) -> testCard(name, CardType.Prophecy, House.Prophecy).copy(sort = sort) }

        assertEquals(listOf("C", "A", "B", "D"), prophecies.sorted().map { it.card.cardTitle })
    }

    private fun mvCard(index: Int, house: House, sort: Int? = null) = KeyForgeCard(
        id = "card-$index", card_title = "Card $index", house = house.masterVaultValue,
        card_type = if (house == House.Prophecy) "Prophecy" else "Action",
        front_image = "", card_text = "", amber = 0, power = null, armor = null, rarity = "Common",
        card_number = index.toString(), expansion = Expansion.PROPHETIC_VISIONS.expansionNumber,
        is_maverick = false, is_anomaly = false, is_enhanced = false, is_non_deck = false, sort_override = sort,
    )
}
