import { Button, Typography } from "@material-ui/core"
import { GetApp } from "@material-ui/icons"
import { format, parseISO } from "date-fns"
import { observer } from "mobx-react"
import * as React from "react"
import { useEffect } from "react"
import { spacing } from "../config/MuiConfig"
import { PatreonRewardsTier } from "../generated-src/PatreonRewardsTier"
import { ConfirmKeyButton } from "../mui-restyled/KeyButton"
import { Loader } from "../mui-restyled/Loader"
import { PatreonRequired } from "../thirdpartysites/patreon/PatreonRequired"
import { userStore } from "../user/UserStore"
import { dataExportStore } from "./DataExportStore"

export const dataExportPatreonTier = PatreonRewardsTier.SUPPORT_SOPHISTICATION

const readableDateTime = (instant: string) => format(parseISO(instant), "MMM d, yyyy, h:mm a")

export const DataExportDownload = observer(() => {
    const canDownload = userStore.patronLevelEqualToOrHigher(dataExportPatreonTier)
    const userId = userStore.userId
    // Only show info loaded for the current user, even before the effect below runs after a user change.
    const info = dataExportStore.infoFor(userId)
    const isCurrentUser = dataExportStore.isUser(userId)

    useEffect(() => {
        dataExportStore.setUser(userId)
        if (canDownload && userId != null) {
            dataExportStore.findInfo()
        }
    }, [canDownload, userId])

    // Refresh when an active link expires so it isn't shown after it stops working.
    useEffect(() => {
        if (!canDownload || info?.linkExpires == null) {
            return
        }
        const msUntilExpired = parseISO(info.linkExpires).getTime() - Date.now()
        const timeout = setTimeout(dataExportStore.findInfo, Math.max(msUntilExpired, 0) + 1000)
        return () => clearTimeout(timeout)
    }, [canDownload, info?.linkExpires])

    if (userStore.loginInProgress) {
        return <Loader/>
    }

    return (
        <PatreonRequired requiredLevel={dataExportPatreonTier} style={{marginTop: spacing(2)}}>
            {info == null ? (
                dataExportStore.loading || !isCurrentUser ? <Loader/> : <Button onClick={dataExportStore.findInfo}>Retry Loading Export</Button>
            ) : !info.exportAvailable ? (
                <Typography>
                    The data export hasn't been generated yet. Please check back soon!
                </Typography>
            ) : (
                <div>
                    <Typography variant={"body2"} color={"textSecondary"} style={{marginBottom: spacing(2)}}>
                        Current export generated {readableDateTime(info.exportCreated!)} with{" "}
                        {info.deckCount!.toLocaleString()} decks and {info.cardCount!.toLocaleString()} cards
                        ({(info.exportSizeBytes! / 1024 / 1024).toFixed(0)} MB zipped).
                    </Typography>
                    {info.link != null && !info.canGenerateLink ? (
                        <div>
                            <Button
                                variant={"contained"}
                                color={"secondary"}
                                href={info.link}
                                startIcon={<GetApp/>}
                            >
                                Download Data Export
                            </Button>
                            <Typography style={{marginTop: spacing(2)}}>
                                This link expires at {readableDateTime(info.linkExpires!)}. A download that has started
                                before then will finish, but it can't be restarted or resumed after the link expires.
                            </Typography>
                        </div>
                    ) : info.canGenerateLink ? (
                        <div style={{display: "flex", justifyContent: "center"}}>
                            <ConfirmKeyButton
                                variant={"contained"}
                                color={"secondary"}
                                disabled={dataExportStore.generatingLink && isCurrentUser}
                                title={"Generate Download Link"}
                                description={
                                    "Please only download the data export once per month. Each download costs real money to serve, " +
                                    "so downloading it once helps keep the site's costs low. You're welcome to share the downloaded file " +
                                    "with other users! You can generate one link per monthly export, and it will be active for 15 minutes."
                                }
                                confirmButtonName={"Generate Link"}
                                onConfirm={dataExportStore.generateLink}
                            >
                                Generate Download Link
                            </ConfirmKeyButton>
                        </div>
                    ) : (
                        <Typography>
                            You've already generated a download link for the current export. You'll be able to generate a new
                            link after the export is refreshed at the start of next month.
                        </Typography>
                    )}
                </div>
            )}
        </PatreonRequired>
    )
})
