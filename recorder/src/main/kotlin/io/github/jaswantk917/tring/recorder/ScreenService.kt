package io.github.jaswantk917.tring.recorder

import android.telecom.Call
import android.telecom.InCallService

/** Telecom's line into the recorder on every call; it only acts on one Tring handed over. */
class ScreenService : InCallService() {
    override fun onCreate() {
        super.onCreate()
        current = this
    }

    override fun onDestroy() {
        ScreenNotification.clear(this)
        if (current === this) current = null
        super.onDestroy()
    }

    override fun onCallAdded(call: Call) = Screening.added(this, call)

    override fun onCallRemoved(call: Call) {
        Screening.removed(call)
        if (calls.isEmpty()) {
            ScreenNotification.clear(this)
            CallAssist.stop(this)
        }
    }

    companion object {
        @Volatile var current: ScreenService? = null
            private set
    }
}
