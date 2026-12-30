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

    findInfo = () => {
        this.loading = true
        axios.get(`${DataExportStore.SECURE_CONTEXT}/download-link`)
            .then((response: AxiosResponse<DataExportDownloadInfo>) => {
                this.info = response.data
            })
            .finally(() => this.loading = false)
    }

    generateLink = async () => {
        this.generatingLink = true
        try {
            const response: AxiosResponse<DataExportDownloadInfo> = await axios.post(`${DataExportStore.SECURE_CONTEXT}/download-link`)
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
