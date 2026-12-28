package com.chrisgrou.mytube.cast

import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONException
import org.json.JSONObject
import java.io.IOException

/** Title and channel of a video, or null if YouTube doesn't say. Blocking. */
fun fetchTitleAndChannel(videoId: String): Pair<String, String>? {
    val url = "https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3D$videoId"
    return try {
        OkHttpClient().newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return null
            val video = JSONObject(response.body!!.string())
            video.optString("title") to video.optString("author_name")
        }
    } catch (e: IOException) {
        null
    } catch (e: JSONException) {
        null
    }
}
