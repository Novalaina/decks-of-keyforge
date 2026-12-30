import axios, { AxiosResponse } from "axios"
import { makeObservable, observable } from "mobx"
import { HttpConfig } from "../config/HttpConfig"

export interface DataExportDownloadInfo {
    exportAvailable: boolean
    exportCreated?: string
    exportSizeBytes?: number
    deckCount?: number
    cardCount?: number
    canGenerateLink: boolean
    link?: string
    linkExpires?: string
}

export class DataExportStore {
    static readonly SECURE_CONTEXT = HttpConfig.API + "/data-exports/secured"

    @observable
    info?: DataExportDownloadInfo

    @observable
    loading = false

    @observable
    generatingLink = false

    private infoRequestVersion = 0

    findInfo = () => {
        const requestVersion = ++this.infoRequestVersion
        this.loading = true
        axios.get(`${DataExportStore.SECURE_CONTEXT}/download-link`)
            .then((response: AxiosResponse<DataExportDownloadInfo>) => {
                if (requestVersion === this.infoRequestVersion) {
                    this.info = response.data
                }
            })
            .finally(() => this.loading = false)
    }

    generateLink = async () => {
        ++this.infoRequestVersion
        this.generatingLink = true
        try {
            const response: AxiosResponse<DataExportDownloadInfo> = await axios.post(`${DataExportStore.SECURE_CONTEXT}/download-link`)
            ++this.infoRequestVersion
            this.info = response.data
        } catch (e) {
            // The axios error interceptor shows the error message. Refresh in case another tab already used this export's link.
            this.findInfo()
        } finally {
            this.generatingLink = false
        }
    }

    constructor() {
        makeObservable(this)
    }
}

export const dataExportStore = new DataExportStore()
