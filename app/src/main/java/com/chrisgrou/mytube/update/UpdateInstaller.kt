package com.chrisgrou.mytube.update

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

/** Downloads the update APK into the app's private cache and hands it to the
 *  system package installer, which shows Android's own install-confirmation UI. */
object UpdateInstaller {

    private const val ATTEMPTS = 5

    private val client = OkHttpClient()

    /**
     * Every build replaces the one before it, whose APK is then gone: what was found
     * a while ago may no longer be there, and for some seconds in between nothing is.
     * So this looks again for the latest, and once more after a 404.
     */
    suspend fun <T> withLatest(
        find: suspend () -> UpdateInfo,
        pauseMs: Long = 6_000,
        download: suspend (UpdateInfo) -> T,
    ): T {
        repeat(ATTEMPTS - 1) {
            try {
                return download(find())
            } catch (e: HttpException) {
                if (e.code != 404) throw e
                delay(pauseMs)
            }
        }
        return download(find())
    }

    suspend fun downloadApk(context: Context, url: String, onProgress: (Float) -> Unit = {}): Uri =
        withContext(Dispatchers.IO) {
            val dir = File(context.cacheDir, "updates").apply { mkdirs() }
            val file = File(dir, "update.apk")
            val request = Request.Builder().url(url).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw HttpException(response.code, "HTTP ${response.code}")
                val body = response.body ?: error("Empty response body")
                val total = body.contentLength()
                file.outputStream().use { out ->
                    body.byteStream().use { input ->
                        val buffer = ByteArray(8 * 1024)
                        var readSoFar = 0L
                        var n: Int
                        while (input.read(buffer).also { n = it } >= 0) {
                            if (n == 0) continue
                            out.write(buffer, 0, n)
                            readSoFar += n
                            if (total > 0) onProgress(readSoFar.toFloat() / total)
                        }
                    }
                }
            }
            FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        }

    fun launchInstall(context: Context, apkUri: Uri) {
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(apkUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(intent)
    }

    fun canRequestInstall(context: Context): Boolean = context.packageManager.canRequestPackageInstalls()
}
