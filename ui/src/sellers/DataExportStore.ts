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

    // The user that info, and any in-flight requests, belong to.
    @observable
    private userId?: string

    @observable
    loading = false

    @observable
    generatingLink = false

    private infoRequestVersion = 0

    /**
     * Download info is per user, so clear it and ignore in-flight responses when the logged in user changes.
     */
    setUser = (userId?: string) => {
        if (userId === this.userId) {
            return
        }
        this.userId = userId
        ++this.infoRequestVersion
        this.info = undefined
        this.loading = false
        this.generatingLink = false
    }

    infoFor = (userId?: string) => this.isUser(userId) ? this.info : undefined

    isUser = (userId?: string) => userId != null && userId === this.userId

    findInfo = () => {
        const requestVersion = ++this.infoRequestVersion
        this.loading = true
        axios.get(`${DataExportStore.SECURE_CONTEXT}/download-link`)
            .then((response: AxiosResponse<DataExportDownloadInfo>) => {
                if (requestVersion === this.infoRequestVersion) {
                    this.info = response.data
                }
            })
            .finally(() => {
                if (requestVersion === this.infoRequestVersion) {
                    this.loading = false
                }
            })
    }

    generateLink = async () => {
        const userId = this.userId
        ++this.infoRequestVersion
        this.generatingLink = true
        try {
            const response: AxiosResponse<DataExportDownloadInfo> = await axios.post(`${DataExportStore.SECURE_CONTEXT}/download-link`)
            if (userId === this.userId) {
                ++this.infoRequestVersion
                this.info = response.data
            }
        } catch (e) {
            // The axios error interceptor shows the error message. Refresh in case another tab already used this export's link.
            if (userId === this.userId) {
                this.findInfo()
            }
        } finally {
            if (userId === this.userId) {
                this.generatingLink = false
            }
        }
    }

    constructor() {
        makeObservable(this)
    }
}

export const dataExportStore = new DataExportStore()
