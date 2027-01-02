package com.thing.assistant

import android.os.Build
import android.telecom.Call
import android.telecom.CallScreeningService
import android.telecom.Connection

/**
 * Screens every incoming call (needs the "call screening app" role):
 * 1. Starred contacts and hidden numbers ring normally.
 * 2. Spam (blocklist, telemarketer prefixes, failed caller verification) is declined silently.
 * 3. In busy mode (reject), other callers are declined and get the auto-reply SMS.
 */
class ThingCallScreeningService : CallScreeningService() {
    override fun onScreenCall(details: Call.Details) {
        val allow = CallResponse.Builder().build()
        if (details.callDirection != Call.Details.DIRECTION_INCOMING) { respondToCall(details, allow); return }

        val number = details.handle?.schemeSpecificPart
        if (number.isNullOrBlank() || BusyMode.isVip(this, number)) { respondToCall(details, allow); return }

        val verificationFailed = Build.VERSION.SDK_INT >= 30 &&
            details.callerNumberVerificationStatus == Connection.VERIFICATION_STATUS_FAILED
        val reject = CallResponse.Builder()
            .setDisallowCall(true)
            .setRejectCall(true)
            .setSkipNotification(true)
            .build()

        if (BusyMode.isSpam(this, number, verificationFailed)) {
            BusyMode.countSpam(this)
            respondToCall(details, reject) // silent: no SMS, no notification
            return
        }
        if (BusyMode.enabled(this) && BusyMode.mode(this) == BusyMode.MODE_REJECT_SMS) {
            respondToCall(details, reject)
            BusyMode.handleCaller(this, number)
            return
        }
        respondToCall(details, allow)
    }
}
