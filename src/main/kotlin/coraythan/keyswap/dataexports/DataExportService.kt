package coraythan.keyswap.dataexports

import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.StreamWriteFeature
import com.fasterxml.jackson.databind.json.JsonMapper
import com.fasterxml.jackson.module.kotlin.kotlinModule
import coraythan.keyswap.cards.dokCardNumber
import coraythan.keyswap.config.Env
import coraythan.keyswap.emails.EmailService
import coraythan.keyswap.now
import coraythan.keyswap.sasupdate.SasVersionRepo
import coraythan.keyswap.scheduledException
import coraythan.keyswap.thirdpartyservices.S3Service
import jakarta.annotation.PreDestroy
import net.javacrumbs.shedlock.core.DefaultLockingTaskExecutor
import net.javacrumbs.shedlock.core.LockConfiguration
import net.javacrumbs.shedlock.core.LockProvider
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.jdbc.core.RowCallbackHandler
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.stereotype.Service
import java.io.BufferedOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.sql.ResultSet
import java.sql.Timestamp
import java.time.Duration
import java.time.Instant
import java.time.OffsetDateTime
import java.time.YearMonth
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.system.measureTimeMillis

private const val dataExportSchemaVersion = 1
private const val deckPageSize = 5000
private const val exportsToKeep = 2
private const val tempFilePrefix = "dok-data-export"
private const val exportKeyPrefix = "exports/"
private val orphanedExportMinAge: Duration = Duration.ofDays(1)
private const val minFreeTempBytes = 2L * 1024 * 1024 * 1024
// The export is abandoned if free space drops below this while writing, so it can't fill the disk.
private const val reservedFreeTempBytes = 1L * 1024 * 1024 * 1024

// Deck columns selected before the deck_sas_values_searchable columns. Keep in sync with deckPageSql.
private const val deckColumnCount = 18

private val deckPageSql = """
    SELECT d.keyforge_id, d.name, d.expansion, d.power_level, d.chains, d.wins, d.losses,
           d.wishlist_count, d.funny_count, d.evil_twin, d.card_ids, d.token_number, d.house_names_string,
           tok.card_title AS token_name, d.bonus_icons_string, d.import_date_time, d.twin_id, d.id,
           dsvs.*
    FROM deck d
    LEFT JOIN deck_sas_values_searchable dsvs ON dsvs.deck_id = d.id
    LEFT JOIN token tok ON tok.id = d.token_number
    WHERE d.id > ?
    ORDER BY d.id
    LIMIT ?
""".trimIndent()

private val cardsSql = """
    SELECT c.*, COALESCE(t.traits, ARRAY[]::varchar[]) AS traits
    FROM card c
    LEFT JOIN (
        SELECT card_id, array_agg(traits ORDER BY traits) AS traits
        FROM card_traits
        WHERE traits IS NOT NULL
        GROUP BY card_id
    ) t ON t.card_id = c.id
    ORDER BY c.id
""".trimIndent()

val dataExportZone: ZoneId = ZoneId.of("America/Los_Angeles")

private class NotEnoughDiskSpaceException(message: String) : RuntimeException(message)

@Service
class DataExportService(
    private val jdbcTemplate: JdbcTemplate,
    private val dataExportRepo: DataExportRepo,
    private val sasVersionRepo: SasVersionRepo,
    private val s3Service: S3Service,
    private val emailService: EmailService,
    lockProvider: LockProvider,
    @Value("\${env}")
    private val env: Env,
) {

    private val log = LoggerFactory.getLogger(this::class.java)

    private val jsonMapper = JsonMapper.builder()
        .addModule(kotlinModule())
        .disable(StreamWriteFeature.AUTO_CLOSE_TARGET)
        .build()

    private val lockingTaskExecutor = DefaultLockingTaskExecutor(lockProvider)

    // Exports can take hours, so they run here instead of tying up one of the shared scheduler threads.
    private val exportExecutor: ExecutorService = Executors.newSingleThreadExecutor { runnable ->
        Thread(runnable, "DataExportGenerator").apply { isDaemon = true }
    }
    private val exportRunning = AtomicBoolean(false)

    // Failed exports retry every 6 hours, so limit low disk space emails to one a day.
    @Volatile
    private var lastLowDiskSpaceEmail: Instant? = null

    /**
     * Starts at midnight Pacific on the 1st of each month. The later checks only generate an export if this month's
     * export doesn't exist yet, so a skipped or failed run is retried.
     */
    @Scheduled(cron = "0 0 */6 * * *", zone = "America/Los_Angeles")
    fun generateMonthlyDataExport() {
        if (env != Env.prod) {
            log.info("Data export: skipping because environment is not production.")
            return
        }
        try {
            deleteOrphanedExports()
        } catch (e: Throwable) {
            log.error("$scheduledException deleting orphaned data exports", e)
        }
        try {
            val latest = dataExportRepo.findFirstByOrderByCreatedDesc()
            val currentMonth = YearMonth.now(dataExportZone)
            if (latest != null && YearMonth.from(latest.created.withZoneSameInstant(dataExportZone)) == currentMonth) return
            startDataExport()
        } catch (e: Throwable) {
            log.error("$scheduledException checking whether to generate a data export", e)
        }
    }

    private fun startDataExport() {
        if (!exportRunning.compareAndSet(false, true)) {
            log.info("Data export: generation already running on this instance.")
            return
        }
        try {
            exportExecutor.execute {
                try {
                    lockingTaskExecutor.executeWithLock(
                        Runnable { generateDataExport() },
                        LockConfiguration(Instant.now(), "generateDataExport", Duration.ofHours(12), Duration.ofMinutes(1))
                    )
                } catch (e: Throwable) {
                    log.error("$scheduledException generating data export", e)
                } finally {
                    exportRunning.set(false)
                }
            }
        } catch (e: Throwable) {
            exportRunning.set(false)
            throw e
        }
    }

    @PreDestroy
    fun shutdown() {
        exportExecutor.shutdownNow()
    }

    private fun generateDataExport() {
        val latest = dataExportRepo.findFirstByOrderByCreatedDesc()
        val currentMonth = YearMonth.now(dataExportZone)
        if (latest != null && YearMonth.from(latest.created.withZoneSameInstant(dataExportZone)) == currentMonth) return
        if (sasVersionRepo.findFirstBySasUpdateCompletedTimestampNullAndSasScoresUpdatedTrueOrderByIdDesc() != null) {
            log.info("Data export: skipping because a new SAS version is about to be activated. Will retry later.")
            return
        }

        val sasVersion = activeSasVersion()
        val created = now()
        val objectKey = "${exportKeyPrefix}dok-data-export-${created.withZoneSameInstant(dataExportZone).format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm"))}.zip"
        val tempDir = exportTempDir()
        deleteLeftoverTempFiles(tempDir)
        val requiredBytes = maxOf(
            minFreeTempBytes,
            (dataExportRepo.findFirstByOrderByCreatedDesc()?.sizeBytes ?: 0) * 5 / 4 + reservedFreeTempBytes
        )
        val freeBytes = Files.getFileStore(tempDir).usableSpace
        if (freeBytes < requiredBytes) {
            notifyLowDiskSpace("Data export: didn't start because only ${formatBytes(freeBytes)} is free in $tempDir and it needs ${formatBytes(requiredBytes)}.")
            return
        }
        val file = Files.createTempFile(tempDir, tempFilePrefix, ".zip")
        log.info("Data export: starting generation of $objectKey for SAS version $sasVersion")

        try {
            var counts: Pair<Long, Int>
            val msToWrite = measureTimeMillis {
                counts = writeExportZip(file, created.toInstant(), sasVersion)
            }
            val (deckCount, cardCount) = counts

            if (activeSasVersion() != sasVersion) {
                log.warn("Data export: SAS version changed during generation. Discarding export and retrying later.")
                return
            }

            val sizeBytes = Files.size(file)
            log.info("Data export: wrote $deckCount decks and $cardCount cards ($sizeBytes bytes) in ${msToWrite / 1000}s. Uploading.")
            s3Service.uploadDataExport(file, objectKey)

            try {
                dataExportRepo.save(
                    DataExport(
                        objectKey = objectKey,
                        sasVersion = sasVersion,
                        deckCount = deckCount,
                        cardCount = cardCount,
                        sizeBytes = sizeBytes,
                        created = created,
                    )
                )
            } catch (e: Throwable) {
                try {
                    s3Service.deleteDataExport(objectKey)
                    log.info("Data export: deleted $objectKey because its database record couldn't be saved")
                } catch (deleteException: Throwable) {
                    log.error("Data export: couldn't delete $objectKey after its record failed to save. " +
                            "It will be removed by the orphaned export cleanup.", deleteException)
                }
                throw e
            }
            log.info("Data export: published $objectKey")

            deleteOldExports()
        } catch (e: NotEnoughDiskSpaceException) {
            notifyLowDiskSpace(e.message!!)
        } finally {
            Files.deleteIfExists(file)
        }
    }

    /**
     * Amazon Linux 2023 mounts /tmp in RAM, so prefer the disk-backed /var/tmp when it exists.
     */
    private fun exportTempDir(): Path {
        val varTmp = Path.of("/var/tmp")
        return if (Files.isDirectory(varTmp) && Files.isWritable(varTmp)) varTmp else Path.of(System.getProperty("java.io.tmpdir"))
    }

    // Removes zips left behind if the app stopped mid-export. Only one export runs per instance, so none are in use.
    private fun deleteLeftoverTempFiles(tempDir: Path) {
        Files.newDirectoryStream(tempDir, "$tempFilePrefix*.zip").use { leftovers ->
            leftovers.forEach {
                log.info("Data export: deleting leftover temp file $it")
                Files.deleteIfExists(it)
            }
        }
    }

    private fun activeSasVersion() = sasVersionRepo.findFirstBySasUpdateCompletedTimestampNotNullOrderByIdDesc().version

    /**
     * Deletes uploaded archives with no database record, e.g. if the app stopped between the upload and saving the
     * record. Recent uploads are skipped because their record may still be saving.
     */
    private fun deleteOrphanedExports() {
        val knownKeys = dataExportRepo.findAll().map { it.objectKey }.toSet()
        val cutoff = Instant.now().minus(orphanedExportMinAge)
        s3Service.listDataExports(exportKeyPrefix)
            .filter { it.key !in knownKeys && it.lastModified.isBefore(cutoff) }
            .forEach {
                try {
                    s3Service.deleteDataExport(it.key)
                    log.info("Data export: deleted orphaned export ${it.key}")
                } catch (e: Throwable) {
                    log.error("Data export: couldn't delete orphaned export ${it.key}", e)
                }
            }
    }

    private fun deleteOldExports() {
        dataExportRepo.findAllByOrderByCreatedDesc()
            .drop(exportsToKeep)
            .forEach {
                try {
                    s3Service.deleteDataExport(it.objectKey)
                    dataExportRepo.delete(it)
                    log.info("Data export: deleted old export ${it.objectKey}")
                } catch (e: Throwable) {
                    log.error("Data export: couldn't delete old export ${it.objectKey}", e)
                }
            }
    }

    private fun writeExportZip(file: Path, created: Instant, sasVersion: Int): Pair<Long, Int> {
        ZipOutputStream(BufferedOutputStream(Files.newOutputStream(file), 1 shl 20)).use { zip ->
            zip.putNextEntry(ZipEntry("decks.ndjson"))
            val deckCount = writeDecks(zip, file)
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("cards.json"))
            val cardCount = writeCards(zip)
            zip.closeEntry()

            zip.putNextEntry(ZipEntry("manifest.json"))
            jsonMapper.writerWithDefaultPrettyPrinter().writeValue(zip, manifest(created, sasVersion, deckCount, cardCount))
            zip.closeEntry()

            return deckCount to cardCount
        }
    }

    private fun ensureReservedSpace(file: Path) {
        val freeBytes = Files.getFileStore(file).usableSpace
        if (freeBytes < reservedFreeTempBytes) {
            throw NotEnoughDiskSpaceException(
                "Data export: stopped part-way and deleted the partial file because only ${formatBytes(freeBytes)} " +
                        "was left free on the disk holding $file."
            )
        }
    }

    private fun notifyLowDiskSpace(message: String) {
        log.error("$scheduledException $message Will retry later.")
        val lastEmail = lastLowDiskSpaceEmail
        if (lastEmail != null && lastEmail.isAfter(Instant.now().minus(Duration.ofDays(1)))) return
        try {
            emailService.sendDataExportLowDiskSpaceEmail(message)
            lastLowDiskSpaceEmail = Instant.now()
        } catch (e: Exception) {
            log.error("Data export: couldn't send low disk space email", e)
        }
    }

    private fun formatBytes(bytes: Long) = "%.2f GB".format(bytes / (1024.0 * 1024 * 1024))

    private fun writeDecks(out: OutputStream, file: Path): Long {
        var deckCount = 0L
        var lastDeckId = Long.MIN_VALUE
        jsonMapper.factory.createGenerator(out).use { gen ->
            // Lines are separated by writeLine, so suppress Jackson's default space between root values.
            gen.setRootValueSeparator(null)
            while (true) {
                var rowsInPage = 0
                jdbcTemplate.query(deckPageSql, RowCallbackHandler { rs ->
                    rowsInPage++
                    val deckId = rs.getLong(deckColumnCount)
                    if (deckId == lastDeckId) return@RowCallbackHandler
                    lastDeckId = deckId

                    val deck = columnsToMap(rs, 1..deckColumnCount)
                    val hasSasValues = rs.getObject(deckColumnCount + 1) != null
                    deck["sasValues"] = if (hasSasValues) {
                        columnsToMap(rs, (deckColumnCount + 1)..rs.metaData.columnCount)
                    } else {
                        null
                    }
                    writeLine(gen, deck)
                    deckCount++
                }, lastDeckId, deckPageSize)

                if (rowsInPage < deckPageSize) break
                ensureReservedSpace(file)
                if (deckCount % 500_000 < deckPageSize) log.info("Data export: wrote $deckCount decks")
            }
        }
        return deckCount
    }

    private fun writeCards(out: OutputStream): Int {
        var cardCount = 0
        jsonMapper.factory.createGenerator(out).use { gen ->
            gen.writeStartArray()
            jdbcTemplate.query(cardsSql) { rs ->
                val card = columnsToMap(rs, 1..rs.metaData.columnCount)
                card["dokCardNumber"] = dokCardNumber(
                    rs.getInt("expansion"), rs.getString("card_title"), rs.getString("card_number")
                )
                gen.writeObject(card)
                cardCount++
            }
            gen.writeEndArray()
        }
        return cardCount
    }

    private fun writeLine(gen: JsonGenerator, value: Any) {
        gen.writeObject(value)
        gen.writeRaw('\n')
    }

    private fun columnsToMap(rs: ResultSet, columns: IntRange): LinkedHashMap<String, Any?> {
        val metaData = rs.metaData
        val values = LinkedHashMap<String, Any?>()
        for (column in columns) {
            values[snakeToCamel(metaData.getColumnLabel(column))] = jsonValue(rs.getObject(column))
        }
        return values
    }

    private fun jsonValue(value: Any?): Any? = when (value) {
        null -> null
        is String, is Number, is Boolean -> value
        // DB timestamps are stored in UTC
        is Timestamp -> value.toInstant().toString()
        is OffsetDateTime -> value.toInstant().toString()
        is java.sql.Date -> value.toLocalDate().toString()
        is java.sql.Array -> (value.array as Array<*>).map { jsonValue(it) }
        else -> value.toString()
    }

    private fun manifest(created: Instant, sasVersion: Int, deckCount: Long, cardCount: Int) = linkedMapOf(
        "schemaVersion" to dataExportSchemaVersion,
        "generatedAt" to created.toString(),
        "sasVersion" to sasVersion,
        "deckCount" to deckCount,
        "cardCount" to cardCount,
        "files" to linkedMapOf(
            "decks.ndjson" to "Newline-delimited JSON. One deck per line. Each deck includes a sasValues object " +
                    "with the deck's SAS and search values, or null if the deck hasn't been rated yet.",
            "cards.json" to "JSON array of every card in the card table, including its traits and dokCardNumber.",
            "manifest.json" to "This file.",
        ),
        "notes" to listOf(
            "cardIds and bonusIconsString are JSON-encoded strings, exactly as stored by Decks of KeyForge.",
            "cardIds maps each house to that house's cards. Link a deck card to cards.json by matching the house to " +
                    "house, and expansion, cardNumber and enhanced to the card's expansion, dokCardNumber and enhanced. " +
                    "Use dokCardNumber rather than cardNumber because a few cards share a printed card number.",
            "houseNamesString is a pipe (|) separated list of house names.",
            "Timestamps are ISO-8601 in UTC.",
            "Feel free to share this file. Please credit and link to https://decksofkeyforge.com if you use it.",
        ),
    )

    private fun snakeToCamel(name: String): String {
        val parts = name.lowercase().split('_')
        return parts.first() + parts.drop(1).joinToString("") { it.replaceFirstChar(Char::uppercase) }
    }
}
