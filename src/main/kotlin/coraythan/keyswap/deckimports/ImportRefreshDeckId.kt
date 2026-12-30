package coraythan.keyswap.deckimports

import jakarta.persistence.Entity
import jakarta.persistence.Id
import org.springframework.data.jpa.repository.Query
import org.springframework.data.repository.CrudRepository

@Entity
data class ImportRefreshDeckId(

    @Id
    val deckKeyforgeId: String,
    val processingFailed: Boolean = false,
    val processingFailedReason: String? = null,
    /**
     * Re-fetch a deck that's already in DoK from the Master Vault and resave it. Otherwise existing decks are skipped.
     */
    val refreshExisting: Boolean = false,
)

interface ImportRefreshDeckIdRepo : CrudRepository<ImportRefreshDeckId, String> {
    @Query("SELECT * FROM import_refresh_deck_id WHERE processing_failed = false LIMIT 1", nativeQuery = true)
    fun findOneUnprocessed(): List<ImportRefreshDeckId>
    fun existsByDeckKeyforgeId(deckKeyforgeId: String): Boolean
}
