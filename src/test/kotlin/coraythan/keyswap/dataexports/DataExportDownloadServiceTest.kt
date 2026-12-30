package coraythan.keyswap.dataexports

import coraythan.keyswap.config.BadRequestException
import coraythan.keyswap.now
import coraythan.keyswap.thirdpartyservices.S3Service
import coraythan.keyswap.users.CurrentUserService
import coraythan.keyswap.users.KeyUser
import coraythan.keyswap.users.KeyUserRepo
import coraythan.keyswap.users.UserType
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.Mockito.*
import java.time.ZonedDateTime
import java.util.UUID
import kotlin.time.Duration.Companion.minutes

class DataExportDownloadServiceTest {
    private val exports = mock(DataExportRepo::class.java)
    private val currentUser = mock(CurrentUserService::class.java)
    private val users = mock(KeyUserRepo::class.java)
    private val s3 = mock(S3Service::class.java)
    private val service = DataExportDownloadService(exports, currentUser, users, s3)

    private val export = DataExport(objectKey = "exports/current.zip", sasVersion = 1, deckCount = 10, cardCount = 5, sizeBytes = 100)
    private val user = KeyUser(
        id = UUID.randomUUID(),
        username = "data-export-test",
        email = "data-export-test@example.com",
        password = null,
        type = UserType.USER,
        allowUsersToSeeDeckOwnership = false,
        currencySymbol = "$",
        lastVersionSeen = null,
    )

    @BeforeEach
    fun stub() {
        `when`(exports.findFirstByOrderByCreatedDesc()).thenReturn(export)
        `when`(s3.presignDataExportDownload(export.objectKey, "dok-data-export-${export.created.withZoneSameInstant(dataExportZone).toLocalDate()}.zip", 15.minutes))
            .thenReturn("https://signed-link")
        `when`(users.setDataExportLink(eq(user.id) ?: user.id, anyString(), any(ZonedDateTime::class.java) ?: now(), eq(export.id) ?: export.id))
            .thenReturn(1)
    }

    @Test
    fun `generates one link for the current export and shows it until it expires`() {
        `when`(currentUser.hasPatronLevelOrUnauthorized(dataExportPatreonTier)).thenReturn(user)

        val info = service.generateDownloadLink()

        assertEquals("https://signed-link", info.link)
        assertFalse(info.canGenerateLink)
        assertNotNull(info.linkExpires)
    }

    @Test
    fun `rejects a second link for the same export`() {
        `when`(currentUser.hasPatronLevelOrUnauthorized(dataExportPatreonTier))
            .thenReturn(withLink(generated = now().minusMinutes(20), exportId = export.id))

        assertThrows(BadRequestException::class.java) { service.generateDownloadLink() }
        verifyNoInteractions(s3)
    }

    @Test
    fun `shows an unexpired link for the current export and hides expired links`() {
        `when`(currentUser.hasPatronLevelOrUnauthorized(dataExportPatreonTier))
            .thenReturn(withLink(generated = now().minusMinutes(5), exportId = export.id))
        val active = service.findDownloadInfo()
        assertEquals("https://old-link", active.link)
        assertNotNull(active.linkExpires)
        assertFalse(active.canGenerateLink)

        `when`(currentUser.hasPatronLevelOrUnauthorized(dataExportPatreonTier))
            .thenReturn(withLink(generated = now().minusMinutes(16), exportId = export.id))
        val expired = service.findDownloadInfo()
        assertNull(expired.link)
        assertNull(expired.linkExpires)
        assertFalse(expired.canGenerateLink)
    }

    @Test
    fun `hides an unexpired link for a previous export and allows a new link once the export is refreshed`() {
        `when`(currentUser.hasPatronLevelOrUnauthorized(dataExportPatreonTier))
            .thenReturn(withLink(generated = now().minusMinutes(5), exportId = UUID.randomUUID()))
        val info = service.findDownloadInfo()
        assertNull(info.link)
        assertNull(info.linkExpires)
        assertTrue(info.canGenerateLink)
    }

    private fun withLink(generated: ZonedDateTime, exportId: UUID) = user.copy(
        dataExportLink = "https://old-link",
        dataExportLinkGenerated = generated,
        dataExportLinkExportId = exportId,
    )
}
