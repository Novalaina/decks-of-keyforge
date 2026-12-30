package coraythan.keyswap.thirdpartyservices

import aws.sdk.kotlin.runtime.auth.credentials.StaticCredentialsProvider
import aws.sdk.kotlin.services.s3.S3Client
import aws.sdk.kotlin.services.s3.model.AbortMultipartUploadRequest
import aws.sdk.kotlin.services.s3.model.CompleteMultipartUploadRequest
import aws.sdk.kotlin.services.s3.model.CompletedMultipartUpload
import aws.sdk.kotlin.services.s3.model.CompletedPart
import aws.sdk.kotlin.services.s3.model.CreateMultipartUploadRequest
import aws.sdk.kotlin.services.s3.model.DeleteObjectRequest
import aws.sdk.kotlin.services.s3.model.GetObjectRequest
import aws.sdk.kotlin.services.s3.model.ListObjectsV2Request
import aws.sdk.kotlin.services.s3.model.PutObjectRequest
import aws.sdk.kotlin.services.s3.model.UploadPartRequest
import aws.sdk.kotlin.services.s3.presigners.presignGetObject
import aws.sdk.kotlin.services.s3control.model.S3ObjectMetadata
import aws.smithy.kotlin.runtime.auth.awscredentials.Credentials
import aws.smithy.kotlin.runtime.content.ByteStream
import aws.smithy.kotlin.runtime.http.engine.crt.CrtHttpEngine
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Service
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestTemplate
import org.springframework.web.multipart.MultipartFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.*
import kotlin.time.Duration

private const val dataExportPartSize = 32 * 1024 * 1024

data class DataExportObject(val key: String, val lastModified: java.time.Instant)

@Service
class S3Service(
    @Value("\${aws-access-key}")
    private val awsAccesskey: String,
    @Value("\${aws-secret-key}")
    private val awsSecretkey: String,
    @Value("\${data-export-bucket}")
    private val dataExportBucket: String,

    private val restTemplate: RestTemplate,
) {

    private val log = LoggerFactory.getLogger(this::class.java)

    companion object {
        private const val userContentBucket = "dok-user-content"
        private const val cardImagesBucket = "keyforge-card-images"
        const val cardImagesFolder = "card-images-houses"

        fun userContentUrl(key: String) = "https://$userContentBucket.s3-us-west-2.amazonaws.com/$key"
    }

    private fun s3Client(): S3Client = S3Client {
        httpClient = CrtHttpEngine()
        region = "us-west-2"
        credentialsProvider = StaticCredentialsProvider(
            credentials = Credentials(
                accessKeyId = awsAccesskey,
                secretAccessKey = awsSecretkey
            )
        )
    }

    fun addDeckImage(deckImage: MultipartFile, deckId: Long, userId: UUID, extension: String): String {
        return addImage(deckImage, "deck-ownership", "$deckId-$userId", extension)
    }

    fun addStoreIcon(storeIcon: MultipartFile, userId: UUID, extension: String): String {
        return addImage(storeIcon, "stores", "$userId-icon", extension)
    }

    fun addStoreBanner(storeBanner: MultipartFile, userId: UUID, extension: String): String {
        return addImage(storeBanner, "stores", "$userId-banner", extension)
    }

    fun addGenericUserImg(img: MultipartFile, extension: String): String {
        return addImage(img, "user-imgs", UUID.randomUUID().toString(), extension)
    }

    fun addTeamImg(img: MultipartFile, extension: String, teamId: UUID): String {
        return addImage(img, "teams", teamId.toString(), extension)
    }

    fun addContentCreatorPromoImage(img: MultipartFile, contentCreatorId: UUID, extension: String): String {
        return addImage(img, "content-creators", "$contentCreatorId-promo", extension)
    }

    fun deleteUserContent(objKey: String) {
        runBlocking {
            s3Client().use { s3 ->
                s3.deleteObject(DeleteObjectRequest {
                    bucket = userContentBucket
                    key = objKey
                })
            }
        }
    }

    private fun cardObjKey(cardUrl: String) = "$cardImagesFolder/$cardUrl.png"

    /**
     * Uploads in parts so exports larger than the 5GB single PUT limit still work.
     */
    fun uploadDataExport(file: Path, objKey: String) {
        runBlocking {
            s3Client().use { s3 ->
                val uploadId = checkNotNull(
                    s3.createMultipartUpload(CreateMultipartUploadRequest {
                        bucket = dataExportBucket
                        key = objKey
                        contentType = "application/zip"
                    }).uploadId
                ) { "No upload id for data export upload" }

                try {
                    val parts = mutableListOf<CompletedPart>()
                    Files.newInputStream(file).use { input ->
                        val buffer = ByteArray(dataExportPartSize)
                        var nextPartNumber = 1
                        while (true) {
                            val read = input.readNBytes(buffer, 0, buffer.size)
                            if (read == 0) break
                            val partNumberToUpload = nextPartNumber
                            val response = s3.uploadPart(UploadPartRequest {
                                bucket = dataExportBucket
                                key = objKey
                                this.uploadId = uploadId
                                partNumber = partNumberToUpload
                                body = ByteStream.fromBytes(if (read == buffer.size) buffer else buffer.copyOf(read))
                            })
                            parts.add(CompletedPart {
                                partNumber = partNumberToUpload
                                eTag = response.eTag
                            })
                            nextPartNumber++
                        }
                    }

                    s3.completeMultipartUpload(CompleteMultipartUploadRequest {
                        bucket = dataExportBucket
                        key = objKey
                        this.uploadId = uploadId
                        multipartUpload = CompletedMultipartUpload {
                            this.parts = parts
                        }
                    })
                } catch (e: Throwable) {
                    try {
                        s3.abortMultipartUpload(AbortMultipartUploadRequest {
                            bucket = dataExportBucket
                            key = objKey
                            this.uploadId = uploadId
                        })
                    } catch (abortException: Throwable) {
                        log.error("Couldn't abort data export upload $objKey", abortException)
                    }
                    throw e
                }
            }
        }
    }

    fun presignDataExportDownload(objKey: String, fileName: String, expiresIn: Duration): String {
        return runBlocking {
            s3Client().use { s3 ->
                s3.presignGetObject(GetObjectRequest {
                    bucket = dataExportBucket
                    key = objKey
                    responseContentDisposition = "attachment; filename=\"$fileName\""
                }, expiresIn).url.toString()
            }
        }
    }

    fun listDataExports(prefix: String): List<DataExportObject> {
        return runBlocking {
            s3Client().use { s3 ->
                val objects = mutableListOf<DataExportObject>()
                var token: String? = null
                do {
                    val response = s3.listObjectsV2(ListObjectsV2Request {
                        bucket = dataExportBucket
                        this.prefix = prefix
                        continuationToken = token
                    })
                    response.contents?.forEach { obj ->
                        val key = obj.key
                        val lastModified = obj.lastModified
                        if (key != null && lastModified != null) {
                            objects.add(DataExportObject(key, java.time.Instant.ofEpochSecond(lastModified.epochSeconds)))
                        }
                    }
                    token = if (response.isTruncated == true) response.nextContinuationToken else null
                } while (token != null)
                objects
            }
        }
    }

    fun deleteDataExport(objKey: String) {
        runBlocking {
            s3Client().use { s3 ->
                s3.deleteObject(DeleteObjectRequest {
                    bucket = dataExportBucket
                    key = objKey
                })
            }
        }
    }

    fun checkIfCardImageExists(cardUrl: String): Boolean {

        val objKey = cardObjKey(cardUrl)
        try {
            restTemplate.headForHeaders("https://keyforge-card-images.s3-us-west-2.amazonaws.com/$objKey")
            return true
        } catch (e: HttpClientErrorException) {
            if (e.statusCode == HttpStatus.UNAUTHORIZED || e.statusCode == HttpStatus.FORBIDDEN) {
                // Expected status codes when a card does not exist
                return false
            }
            throw e
        }
    }

    suspend fun addCardImage(image: ByteArray, cardUrl: String) {

        val objKey = cardObjKey(cardUrl)

        s3Client().use { s3 ->

            s3.putObject(PutObjectRequest {
                bucket = cardImagesBucket
                key = objKey
                body = ByteStream.fromBytes(image)
                metadata = S3ObjectMetadata.invoke {
                    cacheControl = "max-age=31536000"
                    contentType = "image/png"
                }.userMetadata
            })

            log.debug("Uploaded image for: $cardUrl")
        }
    }

    private fun addImage(
        image: MultipartFile,
        folderName: String,
        details: String,
        extension: String? = null
    ): String {

        val objKey = "$folderName/$details-${UUID.randomUUID()}${if (extension.isNullOrBlank()) "" else ".$extension"}"

        runBlocking {
            s3Client().use { s3 ->
                s3.putObject(PutObjectRequest {
                    bucket = userContentBucket
                    key = objKey
                    body = ByteStream.fromBytes(image.bytes)
                    metadata = mapOf(
                        "Cache-Control" to "max-age=31536000",
                        "Content-Type" to "image/jpeg",
                    )
                })
            }
        }

        return objKey
    }
}
