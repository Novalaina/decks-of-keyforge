package coraythan.keyswap.deckimports

import coraythan.keyswap.cards.CardService
import coraythan.keyswap.decks.DeckPageService
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.decks.models.Deck
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeck
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeckDto
import coraythan.keyswap.thirdpartyservices.mastervault.KeyforgeApi
import net.javacrumbs.shedlock.core.LockConfiguration
import net.javacrumbs.shedlock.core.LockProvider
import net.javacrumbs.shedlock.core.SimpleLock
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import org.springframework.scheduling.TaskScheduler
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionStatus
import java.util.Optional

class DeckImporterServiceTest {
    private val keyforgeApi = mock(KeyforgeApi::class.java)
    private val cardService = mock(CardService::class.java)
    private val deckRepo = mock(DeckRepo::class.java)
    private val deckCreationService = mock(DeckCreationService::class.java)
    private val refreshRepo = mock(ImportRefreshDeckIdRepo::class.java)
    private val lockProvider = mock(LockProvider::class.java)
    private val transactionManager = mock(PlatformTransactionManager::class.java)

    private val service = DeckImporterService(
        keyforgeApi, cardService, deckRepo, mock(DeckPageService::class.java), deckCreationService, refreshRepo,
        lockProvider, mock(TaskScheduler::class.java), transactionManager,
    )

    private val deckId = "deck-to-refresh"
    private val existingDeck = Deck(keyforgeId = deckId, name = "Stale Deck", expansion = 722, id = 5)
    private val mvDeck = KeyForgeDeckDto(KeyForgeDeck(id = deckId, name = "Stale Deck", expansion = 722))
    private val refreshEntry = ImportRefreshDeckId(deckId, refreshExisting = true)

    @BeforeEach
    fun stub() {
        val lock = mock(SimpleLock::class.java)
        `when`(lockProvider.lock(any(LockConfiguration::class.java) ?: dummyLockConfig())).thenReturn(Optional.of(lock))
        `when`(lock.extend(any(), any())).thenReturn(Optional.empty())
        `when`(transactionManager.getTransaction(any())).thenReturn(mock(TransactionStatus::class.java))
        `when`(refreshRepo.findOneUnprocessed()).thenReturn(listOf(refreshEntry))
        `when`(deckRepo.findByKeyforgeId(deckId)).thenReturn(existingDeck)
        `when`(keyforgeApi.findDeck(deckId, true)).thenReturn(mvDeck)
    }

    @Test
    fun `refreshes an existing deck from the Master Vault instead of skipping it`() {
        `when`(deckCreationService.saveKeyForgeDeck(mvDeck.data, existingDeck))
            .thenReturn(SavedDeckResult(existingDeck.id, deckId))

        service.processDecksToImport()

        verify(cardService).refreshAllCardsForDeck(mvDeck)
        verify(deckCreationService).saveKeyForgeDeck(mvDeck.data, existingDeck)
        verify(refreshRepo).deleteById(deckId)
    }

    @Test
    fun `keeps the refresh flag when a refresh fails`() {
        `when`(deckCreationService.saveKeyForgeDeck(mvDeck.data, existingDeck))
            .thenReturn(SavedDeckResult(error = "Not all houses have 12 cards."))

        service.processDecksToImport()

        verify(refreshRepo, never()).deleteById(deckId)
        verify(refreshRepo).save(
            ImportRefreshDeckId(deckId, processingFailed = true, processingFailedReason = "Not all houses have 12 cards.", refreshExisting = true)
        )
    }

    private fun dummyLockConfig() = LockConfiguration(java.time.Instant.now(), "test", java.time.Duration.ofMinutes(1), java.time.Duration.ZERO)
}
