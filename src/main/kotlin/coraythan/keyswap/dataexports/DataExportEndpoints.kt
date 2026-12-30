package coraythan.keyswap.dataexports

import coraythan.keyswap.Api
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@RestController
@RequestMapping("${Api.base}/data-exports/secured")
class DataExportEndpoints(
    private val dataExportDownloadService: DataExportDownloadService,
) {

    @GetMapping("/download-link")
    fun findDownloadInfo() = dataExportDownloadService.findDownloadInfo()

    @PostMapping("/download-link")
    fun generateDownloadLink() = dataExportDownloadService.generateDownloadLink()
}
