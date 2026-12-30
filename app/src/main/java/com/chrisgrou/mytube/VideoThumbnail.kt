package com.chrisgrou.mytube

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

private val VIDEO_ID = Regex("[\\w-]{11}")
private val CHANNEL_PICTURE = Regex("https://yt3\\.(ggpht|googleusercontent)\\.com/.+")

/**
 * File and how many times to shrink it: 1280x720, which some videos lack,
 * then 320x180, which all have.
 */
private val THUMBNAILS = listOf("hq720.jpg" to 2, "mqdefault.jpg" to 1)

private val httpClient by lazy { OkHttpClient() }

/** Null if there is none, or no network. Blocking. */
fun downloadThumbnail(videoId: String): Bitmap? {
    if (!VIDEO_ID.matches(videoId)) return null
    return THUMBNAILS.firstNotNullOfOrNull { (file, scaleDown) ->
        download("https://i.ytimg.com/vi/$videoId/$file", scaleDown)
    }
}

/** Null if [url] isn't one of YouTube's for channels, or there's no network. Blocking. */
fun downloadChannelPicture(url: String): Bitmap? =
    if (CHANNEL_PICTURE.matches(url)) download(url, scaleDown = 1) else null

private fun download(url: String, scaleDown: Int): Bitmap? = try {
    httpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
        val bytes = if (response.isSuccessful) response.body?.bytes() else null
        val options = BitmapFactory.Options().apply { inSampleSize = scaleDown }
        bytes?.let { BitmapFactory.decodeByteArray(it, 0, it.size, options) }
    }
} catch (e: IOException) {
    null
}
