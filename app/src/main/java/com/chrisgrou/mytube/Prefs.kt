package com.chrisgrou.mytube

import android.content.Context
import com.chrisgrou.mytube.cast.Tv
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Thin wrapper around SharedPreferences for the app's settings and the
 * locally-recorded update history (distinct from the remote GitHub release list).
 */
class Prefs(context: Context) {

    private val sp = context.applicationContext
        .getSharedPreferences("mytube_prefs", Context.MODE_PRIVATE)

    var hideImagePosts: Boolean
        get() = sp.getBoolean(KEY_HIDE_IMAGE_POSTS, true)
        set(value) = sp.edit().putBoolean(KEY_HIDE_IMAGE_POSTS, value).apply()

    /** Besides image posts, which are older and have a preference of their own. */
    fun isHidden(element: HideableElement) = sp.getBoolean(KEY_HIDE_PREFIX + element.id, false)

    fun setHidden(element: HideableElement, hidden: Boolean) =
        sp.edit().putBoolean(KEY_HIDE_PREFIX + element.id, hidden).apply()

    var blockAds: Boolean
        get() = sp.getBoolean(KEY_BLOCK_ADS, true)
        set(value) = sp.edit().putBoolean(KEY_BLOCK_ADS, value).apply()

    /** Replies to a reply go under it, a step to the right, instead of all in a row. */
    var threadedReplies: Boolean
        get() = sp.getBoolean(KEY_THREADED_REPLIES, true)
        set(value) = sp.edit().putBoolean(KEY_THREADED_REPLIES, value).apply()

    var pauseShortForComments: Boolean
        get() = sp.getBoolean(KEY_PAUSE_SHORT_FOR_COMMENTS, false)
        set(value) = sp.edit().putBoolean(KEY_PAUSE_SHORT_FOR_COMMENTS, value).apply()

    /** Avoids the wait that YouTube puts before a video with ads; see FeedScript.kt. */
    var fastStart: Boolean
        get() = sp.getBoolean(KEY_FAST_START, true)
        set(value) = sp.edit().putBoolean(KEY_FAST_START, value).apply()

    /** One of VideoQuality's ids (e.g. "auto", "hd720"); default "auto". */
    var videoQuality: String
        get() = sp.getString(KEY_VIDEO_QUALITY, VideoQuality.AUTO.id) ?: VideoQuality.AUTO.id
        set(value) = sp.edit().putString(KEY_VIDEO_QUALITY, value).apply()

    var homeLayout: HomeLayout
        get() = HomeLayout.fromId(sp.getString(KEY_HOME_LAYOUT, null))
        set(value) = sp.edit().putString(KEY_HOME_LAYOUT, value.id).apply()

    /** Last volume (0f..1f) and mute state the user left a video at. */
    var videoVolume: Float
        get() = sp.getFloat(KEY_VIDEO_VOLUME, 1f)
        set(value) = sp.edit().putFloat(KEY_VIDEO_VOLUME, value).apply()

    /** The column with the chapters, in fullscreen. */
    var chaptersOpen: Boolean
        get() = sp.getBoolean(KEY_CHAPTERS_OPEN, false)
        set(value) = sp.edit().putBoolean(KEY_CHAPTERS_OPEN, value).apply()

    var videoMuted: Boolean
        get() = sp.getBoolean(KEY_VIDEO_MUTED, false)
        set(value) = sp.edit().putBoolean(KEY_VIDEO_MUTED, value).apply()

    /** The TVs that have been paired, the last used first. */
    val tvs: List<Tv>
        get() {
            val stored = sp.getString(KEY_TVS, null)
            if (stored == null) {
                // From when there was only one.
                val id = sp.getString(KEY_TV_SCREEN_ID, null) ?: return emptyList()
                return listOf(Tv(id, sp.getString(KEY_TV_NAME, null) ?: "TV"))
            }
            val array = JSONArray(stored)
            return List(array.length()) { array.getJSONObject(it) }.map { Tv(it.getString("id"), it.getString("name")) }
        }

    /** Adds [tv], or brings it first. */
    fun useTv(tv: Tv) = storeTvs(listOf(tv) + tvs.filter { it.screenId != tv.screenId })

    fun forgetTv(tv: Tv) = storeTvs(tvs.filter { it.screenId != tv.screenId })

    private fun storeTvs(tvs: List<Tv>) {
        val array = JSONArray()
        tvs.forEach { array.put(JSONObject().put("id", it.screenId).put("name", it.name)) }
        sp.edit().putString(KEY_TVS, array.toString()).apply()
    }

    /** Tells this phone apart from others connected to the same TV. */
    val castDeviceId: String
        get() = sp.getString(KEY_CAST_DEVICE_ID, null)
            ?: UUID.randomUUID().toString().also { sp.edit().putString(KEY_CAST_DEVICE_ID, it).apply() }

    /** Version code the app was at last time we recorded a history entry. */
    var lastRecordedVersionCode: Int
        get() = sp.getInt(KEY_LAST_VERSION_CODE, -1)
        set(value) = sp.edit().putInt(KEY_LAST_VERSION_CODE, value).apply()

    // TEMPORARY: diagnosing "app closed during a phone call" — DebugLog is
    // in-memory only, so it's wiped if the process actually dies (crash, or
    // the system killing a backgrounded process). This survives that, since
    // SharedPreferences.apply() is committed to disk immediately. Read once
    // at the next startup (MyTubeApp) and cleared after being folded into
    // DebugLog. Remove once the cause is found.
    var lastCrashInfo: String?
        get() = sp.getString(KEY_LAST_CRASH, null)
        set(value) = sp.edit().putString(KEY_LAST_CRASH, value).apply()

    fun addHistoryEntry(versionName: String, versionCode: Int, timestampMillis: Long) {
        val history = historyEntries().toMutableList()
        history.add(0, HistoryEntry(versionName, versionCode, timestampMillis))
        val arr = JSONArray()
        history.forEach {
            arr.put(JSONObject().apply {
                put("versionName", it.versionName)
                put("versionCode", it.versionCode)
                put("timestamp", it.timestampMillis)
            })
        }
        sp.edit().putString(KEY_HISTORY, arr.toString()).apply()
    }

    fun historyEntries(): List<HistoryEntry> {
        val raw = sp.getString(KEY_HISTORY, null) ?: return emptyList()
        return try {
            val arr = JSONArray(raw)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                HistoryEntry(o.getString("versionName"), o.getInt("versionCode"), o.getLong("timestamp"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    data class HistoryEntry(val versionName: String, val versionCode: Int, val timestampMillis: Long)

    companion object {
        private const val KEY_HIDE_IMAGE_POSTS = "hide_image_posts"
        private const val KEY_BLOCK_ADS = "block_ads"
        private const val KEY_HIDE_PREFIX = "hide_"
        private const val KEY_THREADED_REPLIES = "threaded_replies"
        private const val KEY_PAUSE_SHORT_FOR_COMMENTS = "pause_short_for_comments"
        private const val KEY_FAST_START = "fast_start"
        private const val KEY_HOME_LAYOUT = "home_layout"
        private const val KEY_VIDEO_QUALITY = "video_quality"
        private const val KEY_VIDEO_VOLUME = "video_volume_2"
        // The number drops what v1.13.1 (_2) and v1.22.1 (_3) stored: YouTube had muted the videos, not the user.
        private const val KEY_VIDEO_MUTED = "video_muted_4"
        private const val KEY_CHAPTERS_OPEN = "chapters_open"
        private const val KEY_TVS = "tvs"
        private const val KEY_TV_SCREEN_ID = "tv_screen_id"
        private const val KEY_TV_NAME = "tv_name"
        private const val KEY_CAST_DEVICE_ID = "cast_device_id"
        private const val KEY_LAST_VERSION_CODE = "last_version_code"
        private const val KEY_HISTORY = "update_history"
        private const val KEY_LAST_CRASH = "last_crash_info"
    }
}
