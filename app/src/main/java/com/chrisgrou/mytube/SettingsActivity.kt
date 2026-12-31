package com.chrisgrou.mytube

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import com.chrisgrou.mytube.cast.TvPairingActivity
import com.chrisgrou.mytube.ui.SettingRow
import com.chrisgrou.mytube.ui.showChoiceSheet
import com.chrisgrou.mytube.ui.showTextSheet
import com.chrisgrou.mytube.update.UpdateChecker
import com.chrisgrou.mytube.update.UpdateInfo
import com.chrisgrou.mytube.update.UpdateInstaller
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class SettingsActivity : AppCompatActivity() {

    private lateinit var prefs: Prefs
    private lateinit var rowQuality: SettingRow
    private lateinit var rowTv: SettingRow
    private lateinit var rowHome: SettingRow
    private lateinit var textUpdateTitle: TextView
    private lateinit var textUpdateDetail: TextView
    private lateinit var textUpdateNotes: TextView
    private lateinit var progressUpdate: ProgressBar
    private lateinit var buttonUpdate: Button

    /** The newer version, once a check has found one; what [buttonUpdate] then installs. */
    private var pendingUpdate: UpdateInfo? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)

        prefs = Prefs(this)
        rowQuality = findViewById(R.id.rowQuality)
        rowTv = findViewById(R.id.rowTv)
        rowHome = findViewById(R.id.rowHome)
        textUpdateTitle = findViewById(R.id.textUpdateTitle)
        textUpdateDetail = findViewById(R.id.textUpdateDetail)
        textUpdateNotes = findViewById(R.id.textUpdateNotes)
        progressUpdate = findViewById(R.id.progressUpdate)
        buttonUpdate = findViewById(R.id.buttonUpdate)

        findViewById<View>(R.id.buttonBack).setOnClickListener { finish() }
        rowQuality.setOnClickListener { showVideoQualityPicker() }
        rowHome.setOnClickListener { showHomeLayoutPicker() }
        rowTv.setOnClickListener { if (prefs.tvs.isEmpty()) pairTv() else showTvOptions() }
        findViewById<SettingRow>(R.id.rowBlockAds).bindSwitch(prefs.blockAds) { prefs.blockAds = it }
        findViewById<SettingRow>(R.id.rowHidePosts).bindSwitch(prefs.hideImagePosts) { prefs.hideImagePosts = it }
        for (element in HideableElement.entries) {
            findViewById<SettingRow>(element.row)
                .bindSwitch(prefs.isHidden(element)) { prefs.setHidden(element, it) }
        }
        findViewById<SettingRow>(R.id.rowThreadedReplies)
            .bindSwitch(prefs.threadedReplies) { prefs.threadedReplies = it }
        findViewById<SettingRow>(R.id.rowPauseShortForComments)
            .bindSwitch(prefs.pauseShortForComments) { prefs.pauseShortForComments = it }
        findViewById<SettingRow>(R.id.rowFastStart)
            .bindSwitch(prefs.fastStart) { prefs.fastStart = it }
        findViewById<View>(R.id.rowYouTubeSettings).setOnClickListener { openYouTubeSettings() }
        findViewById<View>(R.id.rowLinks).setOnClickListener { YouTubeLinks.openSystemSettings(this) }
        findViewById<View>(R.id.rowHistory).setOnClickListener { showHistory() }
        findViewById<View>(R.id.rowDebugLog).setOnClickListener { copyDebugLogToClipboard() }

        buttonUpdate.setOnClickListener { pendingUpdate?.let(::downloadAndInstall) ?: checkForUpdates() }
        checkForUpdates()
    }

    override fun onResume() {
        super.onResume()
        rowQuality.summary = VideoQuality.fromId(prefs.videoQuality).label
        rowHome.summary = getString(prefs.homeLayout.label)
        // May have changed in Android's settings, or in TvPairingActivity.
        findViewById<SettingRow>(R.id.rowLinks).summary = YouTubeLinks.status(this).orEmpty()
        showTv()
    }

    /** In MainActivity, which comes back here from them. */
    private fun openYouTubeSettings() {
        val url = Uri.parse(HOME_URL).buildUpon().path(SETTINGS_PAGE_PATH).build()
        startActivity(
            Intent(Intent.ACTION_VIEW, url, this, MainActivity::class.java)
                .putExtra(EXTRA_FROM_APP_SETTINGS, true)
        )
        finish()
    }

    // TEMPORARY: the user has no way to pull Logcat off their device, so this
    // puts DebugLog's lines on the clipboard to paste back into chat.
    private fun copyDebugLogToClipboard() {
        val log = DebugLog.getAll().let { if (it.isEmpty()) it else "Build ${BuildConfig.VERSION_CODE}\n$it" }
        if (log.isBlank()) {
            Toast.makeText(this, R.string.debug_log_empty, Toast.LENGTH_SHORT).show()
            return
        }
        val clipboard = getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(ClipData.newPlainText("MyTube debug log", log))
        val lineCount = log.count { it == '\n' } + 1
        Toast.makeText(this, getString(R.string.debug_log_copied, lineCount), Toast.LENGTH_SHORT).show()
    }

    /** [button] is null while there's nothing to press. */
    private fun showUpdateState(@StringRes title: Int, detail: String, @StringRes button: Int?) {
        textUpdateTitle.setText(title)
        textUpdateDetail.text = detail
        button?.let(buttonUpdate::setText)
        buttonUpdate.isEnabled = button != null
    }

    private fun checkForUpdates() {
        val current = BuildConfig.VERSION_CODE
        val currentBuild = getString(R.string.update_current_build, current)
        buttonUpdate.setText(R.string.check_updates)
        showUpdateState(R.string.checking_updates, currentBuild, button = null)

        lifecycleScope.launch {
            runCatching {
                UpdateChecker.checkForUpdate(BuildConfig.GITHUB_REPO, current)
            }.onSuccess { update ->
                if (update == null) {
                    showUpdateState(R.string.up_to_date, currentBuild, R.string.check_updates)
                    return@launch
                }
                pendingUpdate = update
                showAvailable(update)
                // The first line only repeats the build number.
                val notes = update.releaseNotes.orEmpty().removePrefix("Build #${update.versionCode}").trim()
                textUpdateNotes.text = notes
                textUpdateNotes.isVisible = notes.isNotEmpty()
            }.onFailure { error ->
                showUpdateState(R.string.update_check_failed, error.message ?: currentBuild, R.string.check_updates)
            }
        }
    }

    private fun showAvailable(update: UpdateInfo) = showUpdateState(
        R.string.update_available,
        getString(R.string.update_builds, update.versionCode, BuildConfig.VERSION_CODE),
        R.string.download_install,
    )

    private fun showDownloading(update: UpdateInfo) = showUpdateState(
        R.string.downloading_update,
        getString(R.string.update_current_build, update.versionCode),
        button = null,
    )

    private fun downloadAndInstall(update: UpdateInfo) {
        if (!UpdateInstaller.canRequestInstall(this)) {
            showUpdateState(
                R.string.install_permission_needed,
                getString(R.string.update_permission_detail),
                R.string.download_install,
            )
            startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName")))
            return
        }

        showDownloading(update)
        progressUpdate.progress = 0
        progressUpdate.isVisible = true

        lifecycleScope.launch {
            val result = runCatching {
                UpdateInstaller.withLatest(
                    find = { UpdateChecker.checkForUpdate(BuildConfig.GITHUB_REPO, BuildConfig.VERSION_CODE) ?: update },
                ) { latest ->
                    pendingUpdate = latest
                    showDownloading(latest)
                    UpdateInstaller.downloadApk(this@SettingsActivity, latest.apkUrl) { progress ->
                        progressUpdate.progress = (progress * 100).toInt()
                    }
                }
            }
            progressUpdate.isVisible = false
            result.onSuccess { uri ->
                showAvailable(pendingUpdate ?: update)
                UpdateInstaller.launchInstall(this@SettingsActivity, uri)
            }.onFailure { error ->
                showUpdateState(R.string.update_download_failed, error.message.orEmpty(), R.string.download_install)
            }
        }
    }

    private fun showVideoQualityPicker() {
        val options = VideoQuality.entries
        showChoiceSheet(
            this,
            getString(R.string.pref_quality_title),
            getString(R.string.pref_quality_summary),
            options.map { it.label },
            options.indexOf(VideoQuality.fromId(prefs.videoQuality)),
        ) { index ->
            prefs.videoQuality = options[index].id
            rowQuality.summary = options[index].label
        }
    }

    private fun showHomeLayoutPicker() {
        val options = HomeLayout.entries
        showChoiceSheet(
            this,
            getString(R.string.pref_home_title),
            getString(R.string.pref_home_summary),
            options.map { getString(it.label) },
            options.indexOf(prefs.homeLayout),
        ) { index ->
            prefs.homeLayout = options[index]
            rowHome.summary = getString(options[index].label)
        }
    }

    private fun showTv() {
        rowTv.summary = prefs.tvs.joinToString { it.name }.ifEmpty { getString(R.string.pref_tv_none) }
    }

    private fun pairTv() = startActivity(Intent(this, TvPairingActivity::class.java))

    private fun showTvOptions() {
        val tvs = prefs.tvs
        val options = tvs.map { getString(R.string.pref_tv_forget, it.name) } + getString(R.string.pref_tv_add)
        showChoiceSheet(this, getString(R.string.pref_tv_title), "", options) { index ->
            if (index == tvs.size) {
                pairTv()
            } else {
                prefs.forgetTv(tvs[index])
                showTv()
            }
        }
    }

    private fun showHistory() {
        val formatter = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
        // It grows with every update, and only the latest are useful to see.
        val lines = prefs.historyEntries().take(HISTORY_ENTRIES_SHOWN).map { entry ->
            "build ${entry.versionCode} · ${formatter.format(Date(entry.timestampMillis))}"
        }
        showTextSheet(this, getString(R.string.section_history), lines.ifEmpty { listOf(getString(R.string.history_empty)) })
    }

    private companion object {
        const val HISTORY_ENTRIES_SHOWN = 10
    }
}
