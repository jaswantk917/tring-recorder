package io.github.jaswantk917.tring.recorder

import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Companion link helpers for Tring++ (distributed outside Play Store / on alt stores):
 * detects whether Tring is installed, opens it, or directs users to install Tring on Google Play
 * (or Aurora Store via `market://`) or GitHub Releases.
 */
object TringLink {
    const val PLAY_PACKAGE = "io.github.jaswantk917.chitthighanti"
    const val DEBUG_PACKAGE = "io.github.jaswantk917.chitthighanti.debug"
    const val PLAY_STORE_URL = "https://play.google.com/store/apps/details?id=$PLAY_PACKAGE"
    const val MARKET_URI = "market://details?id=$PLAY_PACKAGE"
    const val GITHUB_RELEASES_URL = "https://github.com/jaswantk917/chitthi-ghanti/releases"

    fun isInstalled(context: Context): Boolean = installedPackage(context) != null

    fun installedPackage(context: Context): String? {
        val pm = context.packageManager
        for (pkg in listOf(PLAY_PACKAGE, DEBUG_PACKAGE)) {
            if (runCatching { pm.getPackageInfo(pkg, 0) }.isSuccess) return pkg
        }
        return null
    }

    fun openTring(context: Context): Boolean {
        val pkg = installedPackage(context) ?: return false
        val ghanti = Intent().setClassName(pkg, "io.github.jaswantk917.ghanti.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(ghanti) }.isSuccess) return true
        val launch = context.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return runCatching { context.startActivity(launch) }.isSuccess
    }

    /** Opens Google Play (or Aurora Store) via `market://`, falling back to the Play web listing. */
    fun openPlayStore(context: Context) {
        val market = Intent(Intent.ACTION_VIEW, Uri.parse(MARKET_URI)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (runCatching { context.startActivity(market) }.isSuccess) return
        val web = Intent(Intent.ACTION_VIEW, Uri.parse(PLAY_STORE_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(web) }
    }

    fun openGitHub(context: Context) {
        val web = Intent(Intent.ACTION_VIEW, Uri.parse(GITHUB_RELEASES_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        runCatching { context.startActivity(web) }
    }
}

/** Tracks whether Tring++'s setup guide has been seen at least once by the user. */
object OnboardingPrefs {
    private const val FILE = "onboarding"
    // Fresh key so longtime users silently auto-skipped in older builds still see onboarding once.
    private const val KEY_DONE = "seen_v2"

    fun isDone(context: Context): Boolean =
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).getBoolean(KEY_DONE, false)

    fun markDone(context: Context) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, true).apply()
    }

    fun reset(context: Context) {
        context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit().putBoolean(KEY_DONE, false).apply()
    }

    /** Show onboarding at least once to every user (existing upgraders included), until completed or skipped. */
    fun shouldShow(context: Context, @Suppress("UNUSED_PARAMETER") recordingReady: Boolean = false): Boolean =
        !isDone(context)
}
