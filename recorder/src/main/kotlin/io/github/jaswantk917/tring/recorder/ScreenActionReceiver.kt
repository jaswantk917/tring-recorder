package io.github.jaswantk917.tring.recorder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Handles Voice (Pick up) and Hang up taps from [ScreenNotification]. */
class ScreenActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        when (intent?.action) {
            ACTION_PICK_UP -> Screening.pickUp()
            ACTION_HANG_UP -> Screening.hangUp()
        }
    }

    companion object {
        const val ACTION_PICK_UP = "io.github.jaswantk917.tring.recorder.SCREEN_PICK_UP"
        const val ACTION_HANG_UP = "io.github.jaswantk917.tring.recorder.SCREEN_HANG_UP"
    }
}
