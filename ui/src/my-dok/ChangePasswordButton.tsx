import {
    Button,
    Dialog,
    DialogActions,
    DialogContent,
    DialogContentText,
    DialogTitle,
    TextField
} from "@material-ui/core"
import axios from "axios"
import * as React from "react"
import { useState } from "react"
import { spacing } from "../config/MuiConfig"
import { KeyButton } from "../mui-restyled/KeyButton"
import { messageStore } from "../ui/MessageStore"
import { userStore } from "../user/UserStore"

export const ChangePasswordButton = (props: {email: string}) => {
    const [open, setOpen] = useState(false)
    return (
        <>
            <Button type={"button"} onClick={() => setOpen(true)}>Change Password</Button>
            {open && <ChangePasswordDialog email={props.email} onClose={() => setOpen(false)}/>}
        </>
    )
}

const ChangePasswordDialog = (props: {email: string, onClose: () => void}) => {
    const [currentPassword, setCurrentPassword] = useState("")
    const [newPassword, setNewPassword] = useState("")
    const [confirmPassword, setConfirmPassword] = useState("")
    const [currentPasswordReadOnly, setCurrentPasswordReadOnly] = useState(true)
    const [loading, setLoading] = useState(false)
    const [error, setError] = useState("")

    const submit = async (event: React.FormEvent<HTMLFormElement>) => {
        event.preventDefault()
        // The dialog is portaled out of the profile form, but React submit events still bubble to it.
        event.stopPropagation()
        if (loading) {
            return
        }
        if (newPassword.length < 8) {
            setError("Please choose a password at least 8 characters long.")
            return
        }
        if (newPassword !== confirmPassword) {
            setError("Please make sure your password and confirm password match.")
            return
        }
        setError("")
        setLoading(true)
        try {
            await userStore.updatePassword(currentPassword, newPassword)
        } catch (requestError) {
            if (!axios.isAxiosError(requestError)) {
                throw requestError
            }
            const message = requestError.response?.data?.message
            setError(typeof message === "string" && message.trim() !== ""
                ? message
                : "Your password could not be changed. Please try again.")
            return
        } finally {
            setLoading(false)
        }
        messageStore.setSuccessMessage("Your password has been changed!")
        props.onClose()
    }

    return (
        <Dialog
            open={true}
            onClose={() => !loading && props.onClose()}
            aria-labelledby={"change-password-title"}
            fullWidth={true}
            maxWidth={"xs"}
        >
            <form onSubmit={submit} autoComplete={"off"}>
                <DialogTitle id={"change-password-title"}>Change Password</DialogTitle>
                <DialogContent>
                    <DialogContentText>
                        Confirm your current password and choose a new password at least 8 characters long.
                    </DialogContentText>
                    <input type={"hidden"} name={"username"} autoComplete={"username"} value={props.email}/>
                    <TextField
                        id={"change-password-current"}
                        name={"currentPassword"}
                        label={"Current Password"}
                        type={"password"}
                        autoComplete={"off"}
                        inputProps={{readOnly: currentPasswordReadOnly}}
                        onFocus={() => setCurrentPasswordReadOnly(false)}
                        value={currentPassword}
                        onChange={event => setCurrentPassword(event.target.value)}
                        required={true}
                        disabled={loading}
                        fullWidth={true}
                        variant={"outlined"}
                        style={{marginBottom: spacing(2)}}
                    />
                    <TextField
                        id={"change-password-new"}
                        name={"newPassword"}
                        label={"New Password"}
                        type={"password"}
                        autoComplete={"new-password"}
                        value={newPassword}
                        onChange={event => setNewPassword(event.target.value)}
                        required={true}
                        inputProps={{minLength: 8}}
                        disabled={loading}
                        fullWidth={true}
                        variant={"outlined"}
                        style={{marginBottom: spacing(2)}}
                    />
                    <TextField
                        id={"change-password-confirm"}
                        name={"confirmPassword"}
                        label={"Confirm New Password"}
                        type={"password"}
                        autoComplete={"new-password"}
                        value={confirmPassword}
                        onChange={event => setConfirmPassword(event.target.value)}
                        required={true}
                        disabled={loading}
                        fullWidth={true}
                        variant={"outlined"}
                    />
                    {error && <DialogContentText role={"alert"} color={"error"}>{error}</DialogContentText>}
                </DialogContent>
                <DialogActions>
                    <Button type={"button"} disabled={loading} onClick={props.onClose}>Cancel</Button>
                    <KeyButton type={"submit"} color={"primary"} loading={loading}>
                        Change Password
                    </KeyButton>
                </DialogActions>
            </form>
        </Dialog>
    )
}
