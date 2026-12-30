package coraythan.keyswap.dataexports

import coraythan.keyswap.config.BadRequestException
import coraythan.keyswap.now
import coraythan.keyswap.patreon.PatreonRewardsTier
import coraythan.keyswap.thirdpartyservices.S3Service
import coraythan.keyswap.users.CurrentUserService
import coraythan.keyswap.users.KeyUser
import coraythan.keyswap.users.KeyUserRepo
import org.slf4j.LoggerFactory
import org.springframework.stereotype.Service
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import kotlin.time.Duration.Companion.minutes
import kotlin.time.toJavaDuration

val dataExportPatreonTier = PatreonRewardsTier.SUPPORT_SOPHISTICATION
private val downloadLinkDuration = 15.minutes

@Service
class DataExportDownloadService(
    private val dataExportRepo: DataExportRepo,
    private val currentUserService: CurrentUserService,
    private val userRepo: KeyUserRepo,
    private val s3Service: S3Service,
) {

    private val log = LoggerFactory.getLogger(this::class.java)

    fun findDownloadInfo(): DataExportDownloadInfo {
        val user = currentUserService.hasPatronLevelOrUnauthorized(dataExportPatreonTier)
        return downloadInfo(user, dataExportRepo.findFirstByOrderByCreatedDesc())
    }

    fun generateDownloadLink(): DataExportDownloadInfo {
        val user = currentUserService.hasPatronLevelOrUnauthorized(dataExportPatreonTier)
        val latest = dataExportRepo.findFirstByOrderByCreatedDesc()
            ?: throw BadRequestException("The data export isn't available yet. Please check back later.")
        val alreadyGenerated = "You've already generated a download link for the current data export. " +
                "You can generate a new link after the export is next refreshed."
        if (user.dataExportLinkExportId == latest.id) throw BadRequestException(alreadyGenerated)

        val generated = now()
        val fileName = "dok-data-export-${latest.created.withZoneSameInstant(dataExportZone).format(DateTimeFormatter.ISO_LOCAL_DATE)}.zip"
        val link = s3Service.presignDataExportDownload(latest.objectKey, fileName, downloadLinkDuration)

        // Conditional update so concurrent requests can't both generate a link for the same export.
        val updated = userRepo.setDataExportLink(user.id, link, generated, latest.id)
        if (updated == 0) throw BadRequestException(alreadyGenerated)
        log.info("Data export: ${user.username} generated a download link for ${latest.objectKey}")

        return downloadInfo(
            user.copy(dataExportLink = link, dataExportLinkGenerated = generated, dataExportLinkExportId = latest.id),
            latest
        )
    }

    private fun downloadInfo(user: KeyUser, latest: DataExport?): DataExportDownloadInfo {
        val linkExpires: ZonedDateTime? = user.dataExportLinkGenerated?.plus(downloadLinkDuration.toJavaDuration())
        val activeLink = if (
            latest != null && user.dataExportLinkExportId == latest.id &&
            user.dataExportLink != null && linkExpires != null && linkExpires.isAfter(now())
        ) {
            user.dataExportLink
        } else {
            null
        }
        return DataExportDownloadInfo(
            exportAvailable = latest != null,
            exportCreated = latest?.created?.toInstant()?.toString(),
            exportSizeBytes = latest?.sizeBytes,
            deckCount = latest?.deckCount,
            cardCount = latest?.cardCount,
            canGenerateLink = latest != null && user.dataExportLinkExportId != latest.id,
            link = activeLink,
            linkExpires = if (activeLink != null) linkExpires?.toInstant()?.toString() else null,
        )
    }
}
