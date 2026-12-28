package com.chrisgrou.mytube

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.verify.domain.DomainVerificationManager
import android.content.pm.verify.domain.DomainVerificationUserState
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi

/** YouTube links that come from other apps: which ones we open, and whether Android sends them here. */
object YouTubeLinks {

    private val URL = Regex("https?://\\S+", RegexOption.IGNORE_CASE)

    /** The YouTube link a VIEW (tapped link) or SEND (shared text) intent carries. */
    fun from(intent: Intent?): String? = when (intent?.action) {
        Intent.ACTION_VIEW -> intent.data?.let(::youTubeUrl)
        Intent.ACTION_SEND -> intent.getStringExtra(Intent.EXTRA_TEXT)?.let(::inText)
        else -> null
    }

    private fun inText(text: String): String? =
        URL.findAll(text).firstNotNullOfOrNull { youTubeUrl(Uri.parse(it.value.trimEnd('.', ',', ')', '"', '\'', '»'))) }

    private fun youTubeUrl(uri: Uri): String? {
        if (uri.scheme?.lowercase() !in setOf("http", "https")) return null
        val host = uri.host?.lowercase() ?: return null
        if (isIn(host, "youtube.com") || isIn(host, "youtu.be")) return uri.toString()
        // Messenger and Facebook put links behind a page of theirs: l.facebook.com/l.php?u=…
        val wrapped = isIn(host, "facebook.com") || isIn(host, "messenger.com")
        return if (wrapped) uri.getQueryParameter("u")?.let { youTubeUrl(Uri.parse(it)) } else null
    }

    private fun isIn(host: String, domain: String) = host == domain || host.endsWith(".$domain")

    /** Whether links open in the app, or null when Android doesn't say (before 12). */
    fun status(context: Context): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        return runCatching { counts(context) }.getOrNull()?.let { (on, all) -> describe(context, on, all) }
    }

    fun describe(context: Context, on: Int, all: Int): String = when (on) {
        0 -> context.getString(R.string.links_none)
        all -> context.getString(R.string.links_all)
        else -> context.getString(R.string.links_some, on, all)
    }

    @RequiresApi(Build.VERSION_CODES.S)
    private fun counts(context: Context): Pair<Int, Int>? {
        val state = context.getSystemService(DomainVerificationManager::class.java)
            ?.getDomainVerificationUserState(context.packageName) ?: return null
        val hosts = state.hostToStateMap.values
        val on = hosts.count { it != DomainVerificationUserState.DOMAIN_STATE_NONE }
        return (if (state.isLinkHandlingAllowed) on else 0) to hosts.size
    }

    /** Android's own screen for it, the only place where it can be changed. */
    fun openSystemSettings(context: Context) {
        val app = Uri.parse("package:${context.packageName}")
        val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, app)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return context.startActivity(details)
        try {
            context.startActivity(Intent(Settings.ACTION_APP_OPEN_BY_DEFAULT_SETTINGS, app))
        } catch (e: ActivityNotFoundException) {
            context.startActivity(details)
        }
    }
}
