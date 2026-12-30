package coraythan.keyswap.dataexports

import coraythan.keyswap.now
import jakarta.persistence.Entity
import jakarta.persistence.Id
import org.springframework.data.repository.CrudRepository
import java.time.ZonedDateTime
import java.util.*

@Entity
data class DataExport(
    val objectKey: String,
    val sasVersion: Int,
    val deckCount: Long,
    val cardCount: Int,
    val sizeBytes: Long,
    val created: ZonedDateTime = now(),

    @Id
    val id: UUID = UUID.randomUUID(),
)

interface DataExportRepo : CrudRepository<DataExport, UUID> {
    fun findFirstByOrderByCreatedDesc(): DataExport?
    fun findAllByOrderByCreatedDesc(): List<DataExport>
}

data class DataExportDownloadInfo(
    val exportAvailable: Boolean,
    val exportCreated: String?,
    val exportSizeBytes: Long?,
    val deckCount: Long?,
    val cardCount: Int?,
    val canGenerateLink: Boolean,
    val link: String?,
    val linkExpires: String?,
)
