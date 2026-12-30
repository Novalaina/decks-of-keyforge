package coraythan.keyswap.deckimports

import coraythan.keyswap.cards.CardService
import coraythan.keyswap.config.BadRequestException
import coraythan.keyswap.decks.DeckPageService
import coraythan.keyswap.decks.DeckPageType
import coraythan.keyswap.decks.DeckRepo
import coraythan.keyswap.expansions.Expansion
import coraythan.keyswap.expansions.activeExpansions
import coraythan.keyswap.scheduledStart
import coraythan.keyswap.scheduledStop
import coraythan.keyswap.thirdpartyservices.mastervault.KeyForgeDeckDto
import coraythan.keyswap.thirdpartyservices.mastervault.KeyforgeApi
import coraythan.keyswap.thirdpartyservices.mastervault.keyforgeApiDeckPageSize
import net.javacrumbs.shedlock.core.LockConfiguration
import net.javacrumbs.shedlock.core.LockProvider
import net.javacrumbs.shedlock.core.SimpleLock
import org.hibernate.exception.ConstraintViolationException
import org.slf4j.LoggerFactory
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.scheduling.TaskScheduler
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.TransactionDefinition
import org.springframework.transaction.support.TransactionTemplate
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClientException
import java.time.Duration
import java.time.Instant
import kotlin.system.measureTimeMillis

private const val lockImportNewDecksFor = "PT1M"
private const val lockImportSkippedDecksFor = "PT3M"
private const val lockProcessDecksToImportFor = "PT1M"
private const val processDecksToImportLockName = "processDecksToImport"
private val processDecksToImportLockDuration = Duration.parse(lockProcessDecksToImportFor)
private val delayBetweenDeckImports = Duration.ofSeconds(4)

var deckImportingUpToDate = false

data class ImportDeckResult(
    val deckKeyforgeId: String,
    val success: Boolean,
    val failureReason: String? = null,
    val masterVaultApiException: Boolean = false,
)

@Service
class DeckImporterService(
    private val keyforgeApi: KeyforgeApi,
    private val cardService: CardService,
    private val deckRepo: DeckRepo,
    private val deckPageService: DeckPageService,
    private val deckCreationService: DeckCreationService,
    private val importRefreshDeckIdRepo: ImportRefreshDeckIdRepo,
    private val lockProvider: LockProvider,
    private val taskScheduler: TaskScheduler,
    transactionManager: PlatformTransactionManager,
) {
    private val log = LoggerFactory.getLogger(this::class.java)
    private val deckImportTransaction = TransactionTemplate(transactionManager).apply {
        propagationBehavior = TransactionDefinition.PROPAGATION_REQUIRES_NEW
    }

    @Scheduled(
        fixedDelayString = "PT30S",
        initialDelayString = "PT30S"
    )
    fun saveRecentDeckIdsToImport() {
        val recentDeckIds = keyforgeApi.findRecentDecks()
        var count = 0
        recentDeckIds.forEach { deckId ->
            if (!importRefreshDeckIdRepo.existsByDeckKeyforgeId(deckId)) {
                importRefreshDeckIdRepo.save(ImportRefreshDeckId(deckKeyforgeId = deckId))
                count++
            }
        }
        log.info("Successfully added $count recent deck IDs to import with explore decks.")
    }

    // TODO Turn this back on when I can get an API key
//    @Scheduled(
//        fixedDelayString = lockImportNewDecksFor,
//        initialDelayString = SchedulingConfig.importNewDecksInitialDelay
//    )
//    @SchedulerLock(
//        name = "importNewDecks",
//        lockAtLeastFor = lockImportNewDecksFor,
//        lockAtMostFor = lockImportNewDecksFor
//    )
    fun importNewDecks() {
        log.info("$scheduledStart new deck import.")

        deckImportingUpToDate = false
        var decksAdded = 0
        var pagesRequested = 0
        val importDecksDuration = measureTimeMillis {
            var currentPage = deckPageService.findCurrentPage(DeckPageType.IMPORT)

            val maxPageRequests = 20
            while (pagesRequested < maxPageRequests) {
                if (pagesRequested != 0) Thread.sleep(3000)
                log.info("Importing decks, making page request $currentPage")
                try {
                    val decks = keyforgeApi.findDecks(currentPage, withCards = true)
                    if (decks == null) {
                        deckImportingUpToDate = true
                        log.info("Got null decks from the api for page $currentPage decks per page $keyforgeApiDeckPageSize")
                        break
                    } else if (decks.data.any {
                            // Only import decks from these sets
                            // this.log.info("Active expansions is: ${activeExpansions.toString()}")
                            !activeExpansions.map { expansion ->
                                expansion.expansionNumber
                            }.contains(it.expansion)
                        }) {

                        log.info(
                            "Stopping deck import. Unknown expansion number among ${decks.data.map { it.expansion }}. Request URL: https://www.keyforgegame.com/api/decks/v2${
                                keyforgeApi.findDecksRequestUrl(
                                    currentPage,
                                    withCards = true
                                )
                            }"
                        )
                        break
                    } else {

                        val decksToSaveCount = decks.data.count()

                        // Import cards first, then save decks
                        decks.data.forEach { cardService.importNewCardsForDeck(KeyForgeDeckDto(it)) }

                        val results = deckCreationService.saveDecks(decks.data.map { KeyForgeDeckDto(it, decks._linked) })

                        if (decksToSaveCount >= keyforgeApiDeckPageSize) {
                            val nextPage = currentPage + 1
                            log.info("Updating next deck page to $nextPage. Saved ${results.size} out of $decksToSaveCount")
                            deckPageService.setCurrentPage(nextPage, DeckPageType.IMPORT)
                        }

                        decksAdded += results.size
                        currentPage++
                        pagesRequested++

                        if (decksToSaveCount < keyforgeApiDeckPageSize) {
                            deckImportingUpToDate = true
                            log.info(
                                "Stopped getting decks. Found $decksToSaveCount in this page. Added ${results.size} < $keyforgeApiDeckPageSize new decks. Expansions: ${
                                    decks.data.map {
                                        Expansion.forExpansionNumberNullable(it.expansion)
                                            ?.toString() ?: "Unknown expansion with id: ${it.expansion}"
                                    }.toSortedSet()
                                }"
                            )
                            break
                        }
                    }
                } catch (e: HttpClientErrorException.TooManyRequests) {
                    log.warn("KeyForge API says we made too many requests. Sad day." + e.message)
                    break
                }
            }
        }
        val deckCountNow = deckRepo.estimateRowCount()
        log.info(
            "$scheduledStop Added $decksAdded decks. Total decks: $deckCountNow.  " +
                    "Pages requested $pagesRequested It took ${importDecksDuration / 1000} seconds."
        )
    }

    /**
     * Starts a chain that processes one deck at a time, scheduling each next deck [delayBetweenDeckImports]
     * after the previous one finishes, so no thread is blocked while waiting. The ShedLock lock is held
     * (and extended after every deck) for the life of the chain, so a new chain can't start until it ends.
     */
    @Scheduled(fixedDelayString = lockProcessDecksToImportFor, initialDelayString = "PT45S")
    fun processDecksToImport() {
        val lock = lockProvider.lock(
            LockConfiguration(Instant.now(), processDecksToImportLockName, processDecksToImportLockDuration, processDecksToImportLockDuration)
        ).orElse(null) ?: return

        log.info("$scheduledStart Process decks to import.")
        processNextDeckToImport(DeckImportRun(lock))
    }

    private class DeckImportRun(var lock: SimpleLock) {
        var imported = 0
        var failed = 0
    }

    private fun processNextDeckToImport(run: DeckImportRun) {
        val stopReason = try {
            // Each call commits its transaction before the next deck is scheduled.
            when (val outcome = processOneDeckToImport()) {
                DeckImportOutcome.Imported -> {
                    run.imported++
                    null
                }
                DeckImportOutcome.Failed -> {
                    run.failed++
                    null
                }
                is DeckImportOutcome.Stopped -> outcome.reason
            }
        } catch (e: Exception) {
            log.error("Unexpected error processing decks to import.", e)
            "Unexpected error: ${e.message}"
        }

        if (stopReason == null) {
            val extendedLock = run.lock.extend(processDecksToImportLockDuration, processDecksToImportLockDuration).orElse(null)
            if (extendedLock != null) {
                run.lock = extendedLock
                taskScheduler.schedule({ processNextDeckToImport(run) }, Instant.now().plus(delayBetweenDeckImports))
                return
            }
            finishDeckImportRun(run, "Lost the processDecksToImport lock.", unlock = false)
        } else {
            finishDeckImportRun(run, stopReason, unlock = true)
        }
    }

    private fun finishDeckImportRun(run: DeckImportRun, stopReason: String, unlock: Boolean) {
        if (unlock) run.lock.unlock()
        log.info(
            "$scheduledStop Imported ${run.imported} decks from decks to process list. " +
                    "${run.failed} failed. Stopped because: $stopReason"
        )
    }

    private sealed interface DeckImportOutcome {
        data object Imported : DeckImportOutcome
        data object Failed : DeckImportOutcome
        data class Stopped(val reason: String) : DeckImportOutcome
    }

    private fun processOneDeckToImport(): DeckImportOutcome {
        var process: ImportRefreshDeckId? = null
        val result = try {
            deckImportTransaction.execute {
                process = importRefreshDeckIdRepo.findOneUnprocessed().firstOrNull()
                val deckToProcess = process
                if (deckToProcess == null) {
                    null
                } else {
                    val result = if (deckToProcess.refreshExisting) {
                        refreshExistingDeck(deckToProcess.deckKeyforgeId)
                    } else {
                        importDeck(deckToProcess.deckKeyforgeId, false)
                    }
                    result.also {
                        if (it.success) {
                            importRefreshDeckIdRepo.deleteById(deckToProcess.deckKeyforgeId)
                        }
                    }
                }
            }
        } catch (e: Exception) {
            val failedProcess = process ?: throw e
            log.warn("Failed processing deck ${failedProcess.deckKeyforgeId}", e)
            markDeckProcessingFailed(failedProcess, e.message)
            return DeckImportOutcome.Failed
        }

        if (result == null) {
            return DeckImportOutcome.Stopped("No more decks to process.")
        }

        val processed = process
            ?: error("Deck import returned a result without selecting a deck.")

        if (result.masterVaultApiException) {
            return DeckImportOutcome.Stopped("Master Vault API exception (likely rate limited): ${result.failureReason}")
        }

        if (!result.success) {
            markDeckProcessingFailed(processed, result.failureReason)
            return DeckImportOutcome.Failed
        }

        return DeckImportOutcome.Imported
    }

    private fun markDeckProcessingFailed(process: ImportRefreshDeckId, reason: String?) {
        deckImportTransaction.execute {
            importRefreshDeckIdRepo.save(
                process.copy(
                    processingFailed = true,
                    processingFailedReason = reason,
                )
            )
        } ?: error("Deck failure status transaction returned no result.")
    }

    private fun refreshExistingDeck(deckId: String): ImportDeckResult {
        val existingDeck = deckRepo.findByKeyforgeId(deckId)
            ?: return importDeck(deckId, false)
        val mvDeck = try {
            keyforgeApi.findDeck(deckId, true)
        } catch (e: RestClientException) {
            log.warn("Master Vault request failed refreshing deck $deckId", e)
            return ImportDeckResult(deckId, success = false, failureReason = e.message, masterVaultApiException = true)
        } ?: return ImportDeckResult(
            deckId,
            success = false,
            failureReason = "Null deck from Master Vault API",
            masterVaultApiException = true,
        )

        cardService.refreshAllCardsForDeck(mvDeck)
        val result = deckCreationService.saveKeyForgeDeck(mvDeck, existingDeck)
        if (result.error == null) log.info("Refreshed existing deck $deckId from the Master Vault")
        return ImportDeckResult(deckId, success = result.error == null, failureReason = result.error)
    }

    fun updateDeck(deckId: String) {
        val existingDeck = deckRepo.findByKeyforgeId(deckId) ?: throw BadRequestException("No deck with id $deckId")
        val mvDeck = if (existingDeck.expansionEnum == Expansion.PROPHETIC_VISIONS) {
            keyforgeApi.findDeck(deckId, withCards = true)
        } else {
            val response = keyforgeApi.findDeckToImport(deckId)
            response?.error?.let { throw BadRequestException(it) }
            response?.deck
        } ?: throw BadRequestException("No deck in MV for $deckId")

        cardService.refreshAllCardsForDeck(mvDeck)
        val result = deckCreationService.saveKeyForgeDeck(mvDeck, existingDeck)
        result.error?.let { throw BadRequestException(it) }
    }

    /**
     * Use Proxy will ensure we use our MV proxy, and don't timeout our requests with the primary service.
     *
     * User imports should always use the proxy. System imports should always use the service itself.
     */
    fun importDeck(deckId: String, useProxy: Boolean = true): ImportDeckResult {
        val preExistingDeck = deckRepo.findByKeyforgeId(deckId)
        if (preExistingDeck != null) {
            return ImportDeckResult(deckKeyforgeId = preExistingDeck.keyforgeId, success = true)
        } else {
            val deck = try {

                val keyforgeDeckDto = if (useProxy) {
                    val deckResponse = keyforgeApi.findDeckToImport(deckId)
                    if (deckResponse?.error != null) {
                        return ImportDeckResult(
                            deckKeyforgeId = deckId,
                            success = false,
                            failureReason = deckResponse.error,
                            masterVaultApiException = true,
                        )
                    } else if (deckResponse?.deck == null) {
                        return ImportDeckResult(
                            deckKeyforgeId = deckId,
                            success = false,
                            failureReason = "Null deck from keyforge API Proxy",
                            masterVaultApiException = true,
                        )
                    }
                    deckResponse.deck
                } else {
                    val deckResponse = keyforgeApi.findDeck(deckId, true) ?: return ImportDeckResult(
                        deckKeyforgeId = deckId,
                        success = false,
                        failureReason = "Null deck from Master Vault API",
                        masterVaultApiException = true,
                    )
                    deckResponse
                }

                keyforgeDeckDto.let { deck ->
                    val expansion = Expansion.forExpansionNumber(deck.data.expansion)
                    if (!activeExpansions.contains(expansion)) {
                        throw BadRequestException("$expansion is not yet enabled for import in DoK.")
                    }
                    val deckWithCards = if (expansion == Expansion.PROPHETIC_VISIONS && deck._linked.cards == null) {
                        keyforgeApi.findDeck(deckId, true)?.takeIf { it._linked.cards != null }
                            ?: return ImportDeckResult(
                                deckId,
                                success = false,
                                failureReason = "Missing Master Vault card links",
                                masterVaultApiException = true,
                            )
                    } else {
                        deck
                    }
                    cardService.importNewCardsForDeck(deckWithCards)
                    deckWithCards
                }
            } catch (e: RestClientException) {
                log.warn("Master Vault request failed importing deck $deckId", e)
                return ImportDeckResult(
                    deckKeyforgeId = deckId,
                    success = false,
                    failureReason = e.message,
                    masterVaultApiException = true,
                )
            }
            return try {
                val result = deckCreationService.saveKeyForgeDeck(deck)
                if (result.keyforgeId == null) {
                    return ImportDeckResult(deckKeyforgeId = deckId, success = false, failureReason = (result.error ?: "") + "No keyforge ID returned.")
                }
                return ImportDeckResult(deckKeyforgeId = result.keyforgeId, success = result.error == null, failureReason = result.error)
            } catch (e: RuntimeException) {
                if (e::class.java == DataIntegrityViolationException::class.java || e::class.java == ConstraintViolationException::class.java) {
                    // We must have a pre-existing deck now
                    log.info("Encountered exception saving deck to import, but it was just the deck already being saved")
                    ImportDeckResult(deckKeyforgeId = deckId, success = true)
                } else {
                    ImportDeckResult(deckKeyforgeId = deckId, success = false, failureReason = e.message)
                }
            }
        }
    }
}
