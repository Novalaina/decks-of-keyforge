package coraythan.keyswap.deckimports

import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.module.kotlin.readValue
import coraythan.keyswap.House
import coraythan.keyswap.alliancedecks.AllianceDeckRepo
import coraythan.keyswap.cards.*
import coraythan.keyswap.cards.dokcards.DokCardCacheService
import coraythan.keyswap.cards.dokcards.toLegacyUrlFriendlyCardTitle
import coraythan.keyswap.cards.extrainfo.CardNumberSetPairOld
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.decks.DeckSasValuesSearchableRepo
import coraythan.keyswap.decks.DeckSasValuesUpdatableRepo
import coraythan.keyswap.decks.models.Deck
import coraythan.keyswap.decks.models.DeckSasValuesSearchable
import coraythan.keyswap.decks.models.DeckSasValuesUpdatable
import coraythan.keyswap.expansions.Expansion
import coraythan.keyswap.sasupdate.SasVersionService
import coraythan.keyswap.synergy.DeckSynergyInfo
import coraythan.keyswap.synergy.synergysystem.DeckSynergyService
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeckDto
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.data.repository.findByIdOrNull
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Propagation
import org.springframework.transaction.annotation.Transactional
import java.util.*

data class SavedDeckResult(
    val id: Long? = null,
    val keyforgeId: String? = null,
    val error: String? = null,
)

@Transactional
@Service
class DeckCreationService(
    private val cardService: CardService,
    private val deckRepo: DeckRepo,
    private val deckSasValuesSearchableRepo: DeckSasValuesSearchableRepo,
    private val deckSasValuesUpdatableRepo: DeckSasValuesUpdatableRepo,
    private val objectMapper: ObjectMapper,
    private val cardRepo: CardRepo,
    private val postProcessDecksService: PostProcessDecksService,
    private val dokCardCacheService: DokCardCacheService,
    private val sasVersionService: SasVersionService,
    private val tokenService: TokenService,
    private val importRefreshDeckIdRepo: ImportRefreshDeckIdRepo,
    private val allianceDeckRepo: AllianceDeckRepo,
) {
    private val log = LoggerFactory.getLogger(this::class.java)

    /**
     * Only set current page if this is auto importing new decks
     *
     * returns Pair(count, newCard)
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    fun saveDecks(deck: List<KeyForgeDeckDto>): List<SavedDeckResult> {
        val savedIds = mutableListOf<SavedDeckResult>()
        deck
            .forEach { mvDeck ->
                val savedId = if (deckRepo.findByKeyforgeId(mvDeck.data.id) == null) saveKeyForgeDeck(
                    mvDeck,
                ) else null
                if (savedId != null) {
                    savedIds.add(savedId)
                }
            }
        return savedIds
    }

    fun saveKeyForgeDeck(
        mvDeck: KeyForgeDeckDto,
        updateDeck: Deck? = null,
    ): SavedDeckResult {
        val keyforgeDeck = mvDeck.data
        val sortOverrides = mvDeck._linked.cards.orEmpty().mapNotNull { card ->
            card.sort_override?.let { card.id to it }
        }.toMap()

        val checkCards =
            (keyforgeDeck.cards ?: keyforgeDeck._links?.cards)
                ?: error("Cards in the deck ${keyforgeDeck.id} are null.")
        val cleanCards = checkCards
            .filter {
                // Skip stupid tide card
                it != "37377d67-2916-4d45-b193-bea6ecd853e3"
            }

        // We handle Tokens in a special way, they are in this card list
        val cardsListWithExtras =
            cleanCards.map { cardRepo.findByIdOrNull(it) ?: error("No card for card id $it") }

        val cardsList = cardsListWithExtras
            .filter { !it.token }
            .let {
                if (keyforgeDeck.expansion == Expansion.MENAGERIE_2024.expansionNumber) {
                    it.map { card ->
                        if (card.cardTitle.toLegacyUrlFriendlyCardTitle() == "its-coming") {
                            // Fix the stupid card number in its coming Menagerie
                            card.copy(cardNumber = "999")
                        } else {
                            card
                        }
                    }
                } else {
                    it
                }
            }

        val housesGrouped =
            cardsList
                .filter { it.house.realHouse }
                .groupBy { it.house }
                .values

        val allHousesHave12 =
            housesGrouped
                .all { it.size == 12 }

        if (allHousesHave12) {
            val token = cardsListWithExtras.firstOrNull { it.token }
            val tokenId = if (token == null) null else tokenService.cardTitleToTokenId(token.cardTitle)

            val expansion = Expansion.forExpansionNumber(keyforgeDeck.expansion)
            if (updateDeck != null && expansion == Expansion.PROPHETIC_VISIONS &&
                cardsList.none { it.house == House.Prophecy && it.id in sortOverrides }
            ) {
                val reason = "Master Vault did not provide a Prophecy order for deck ${keyforgeDeck.id}."
                log.warn(reason)
                return SavedDeckResult(error = reason)
            }
            val houses = keyforgeDeck._links?.houses?.mapNotNull { House.fromMasterVaultValue(it) }
                ?: throw IllegalStateException("Deck didn't have houses.")

            checkHouseAndCardCounts(keyforgeDeck.id, expansion, houses, cardsList.size)

            val bonusIconSimpleCards = keyforgeDeck.createBonusIconsInfo(houses, cardsList)

            val deckToSave = keyforgeDeck.toDeck(updateDeck, tokenId).withBonusIcons(bonusIconSimpleCards)

            try {
                val savedDeck = if (updateDeck != null) {
                    // Do this so we make sure we fix any bad card ids
                    val validatedDeck = validateAndRateDeck(
                        deckToSave, houses, cardsList, token?.cardTitle, sortOverrides = sortOverrides,
                    )
                    deckRepo.save(validatedDeck)
                } else {
                    saveDeck(
                        deckToSave,
                        houses,
                        cardsList,
                        token,
                        sortOverrides,
                    )
                }
                if (updateDeck != null && expansion == Expansion.PROPHETIC_VISIONS) {
                    allianceDeckRepo.findByPropheciesDeckId(savedDeck.keyforgeId).forEach { alliance ->
                        val sourceHouses = alliance.allianceHouses.map { house ->
                            val source = if (house.deckId == savedDeck.id) {
                                savedDeck
                            } else {
                                deckRepo.findByIdOrNull(house.deckId)
                                    ?: error("Missing source deck ${house.deckId} for Alliance ${alliance.id}")
                            }
                            source to house.house
                        }
                        allianceDeckRepo.save(alliance.copy(cardIds = buildPropheticVisionsCardIds(sourceHouses, savedDeck)))
                    }
                }
                return SavedDeckResult(savedDeck.id, savedDeck.keyforgeId)
            } catch (e: DataIntegrityViolationException) {
                if (e.message?.contains("deck_keyforge_id_uk") == true) {
                    log.info("Ignoring unique key exception adding deck with id ${keyforgeDeck.id}.")
                    return SavedDeckResult(error = "Unique key exception adding deck, ignore.")
                } else {
                    throw e
                }
            }
        } else {
            if (!importRefreshDeckIdRepo.existsByDeckKeyforgeId(keyforgeDeck.id)) {
                val reason = "Saving deck: ${keyforgeDeck.id} for later. Not all houses have 12 cards. Cards: ${cardsList.groupBy { it.house }.map { it.value.map { card -> card.cardTitle } }}"
                log.warn(reason)
                importRefreshDeckIdRepo.save(ImportRefreshDeckId(keyforgeDeck.id, processingFailed = true, processingFailedReason = reason))
            } else {
                log.warn("Deck: ${keyforgeDeck.id} was already saved for later. Don't import it.")
            }
            return SavedDeckResult(error = "Not all houses have 12 cards.")
        }
    }

    fun viewTheoreticalDeck(deck: DeckBuildingData): Deck {
        val deckAndCards = makeBasicDeckFromDeckBuilderData(deck)
        return validateAndRateDeck(
            deckAndCards.first,
            deck.cards.keys.toList().filter { it.realHouse },
            deckAndCards.second,
            deck.tokenTitle,
            deck.alliance
        )

    }

    fun buildPropheticVisionsAlliance(
        name: String,
        sourceHouses: List<Pair<Deck, House>>,
        propheciesDeck: Deck,
        tokenName: String?,
    ): Deck = Deck(
        keyforgeId = UUID.randomUUID().toString(),
        name = name,
        expansion = Expansion.PROPHETIC_VISIONS.expansionNumber,
        cardIds = buildPropheticVisionsCardIds(sourceHouses, propheciesDeck),
        houseNamesString = sourceHouses.map { it.second }.sorted().joinToString("|"),
        tokenNumber = tokenName?.let { tokenService.cardTitleToTokenId(it) },
    )

    private fun buildPropheticVisionsCardIds(sourceHouses: List<Pair<Deck, House>>, propheciesDeck: Deck): String {
        val cards = (sourceHouses + (propheciesDeck to House.Prophecy)).flatMap { (deck, house) ->
            objectMapper.readValue<CardIds>(deck.cardIds).cardIds.getValue(house).map { house to it }
        }
        checkHouseAndCardCounts(
            propheciesDeck.keyforgeId, Expansion.PROPHETIC_VISIONS, sourceHouses.map { it.second }, cards.size, alliance = true,
        )
        return objectMapper.writeValueAsString(CardIds.fromCards(cards))
    }

    fun rateDeck(inputDeck: Deck): DeckSynergyInfo {
        val cards = dokCardCacheService.cardsForDeck(inputDeck)
        val token = dokCardCacheService.tokenForDeck(inputDeck)
        val deckSynergyInfo = DeckSynergyService.fromDeckWithCards(inputDeck, cards, token)
        return deckSynergyInfo
    }

    private fun saveDeck(
        deck: Deck,
        houses: List<House>,
        cardsList: List<Card>,
        token: Card?,
        sortOverrides: Map<String, Int>,
    ): Deck {
        val ratedDeck = validateAndRateDeck(deck, houses, cardsList, token?.cardTitle, sortOverrides = sortOverrides)
        val saved = deckRepo.save(ratedDeck)
        val deckSyns = rateDeck(saved)
        val sasVersion = sasVersionService.findSasVersion()
        val dokCards = dokCardCacheService.cardsForDeck(saved)
        deckSasValuesSearchableRepo.save(DeckSasValuesSearchable(saved, dokCards, deckSyns, sasVersion))
        deckSasValuesUpdatableRepo.save(DeckSasValuesUpdatable(saved, dokCards, deckSyns, sasVersion))
        postProcessDecksService.addPostProcessDeck(saved)
        return saved
    }

    private fun validateAndRateDeck(
        deck: Deck,
        houses: List<House>,
        cardsList: List<Card>,
        tokenName: String? = null,
        alliance: Boolean = false,
        sortOverrides: Map<String, Int> = emptyMap(),
    ): Deck {
        checkHouseAndCardCounts(deck.keyforgeId, deck.expansionEnum, houses, cardsList.size, alliance)

        val cardIds = CardIds.fromCards(cardsList.map {
            it.house to CardNumberSetPairOld(it.expansion, it.dokCardNumber(), it.enhanced, sortOverrides[it.id])
        })
        val saveable = deck
            .copy(
                evilTwin = cardsList.any { it.isEvilTwin() },
                houseNamesString = houses.sorted().joinToString("|"),
                cardIds = objectMapper.writeValueAsString(cardIds),
                tokenNumber = if (tokenName == null) {
                    null
                } else {
                    tokenService.cardTitleToTokenId(tokenName)
                }
            )

        check(saveable.cardIds.isNotBlank()) { "Can't save a deck without its card ids: $deck" }

        return saveable
    }

    private fun makeBasicDeckFromDeckBuilderData(deckBuilderData: DeckBuildingData): Pair<Deck, List<Card>> {
        val cards = deckBuilderData.cards.flatMap { entry ->
            entry.value.map {
                val card: Card =
                    cardService.findByExpansionCardName(
                        deckBuilderData.expansion.expansionNumber,
                        it.name,
                        it.enhanced
                    )
                        ?: cardService.findByCardName(it.name)

                card.copy(house = entry.key)
            }
        }
        return Deck(
            keyforgeId = UUID.randomUUID().toString(),
            name = deckBuilderData.name,
            expansion = deckBuilderData.expansion.expansionNumber,
            tokenNumber = if (deckBuilderData.tokenTitle == null) null else tokenService.cardTitleToTokenId(
                deckBuilderData.tokenTitle
            ),
        ) to cards
    }

    private fun checkHouseAndCardCounts(
        id: String,
        expansion: Expansion,
        houses: List<House>,
        cardCount: Int,
        alliance: Boolean = false
    ) {
        if (expansion == Expansion.CRUCIBLE_CLASH && alliance) {
            if (cardCount != 36) {
                error("Deck $id must have ${expansion.expectedCardCount} cards.")
            }
        } else if (cardCount != expansion.expectedCardCount) {
            error("Deck $id must have ${expansion.expectedCardCount} cards.")
        }
        if (expansion.singleHouse && !alliance) {
            if (houses.toSet().size != 1) error("Deck $id must have 1 house.")
        } else  {
            if (houses.toSet().size != 3) error("Deck $id must have 3 houses.")
        }
    }

}
