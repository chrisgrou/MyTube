package com.chrisgrou.mytube.cast

import okhttp3.Call
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.util.concurrent.TimeUnit

/** A TV paired by code. The id stays valid until the TV's app resets it. */
data class Tv(val screenId: String, val name: String)

/** What the TV tells us, in the order it happens. */
sealed interface TvEvent {
    /** [videoId] is null when it's still the same video; [durationMs] is 0 when unknown. */
    data class Playback(
        val videoId: String?,
        val playing: Boolean,
        val positionMs: Long,
        val durationMs: Long,
    ) : TvEvent

    /** The app is open but no video is. */
    object NothingPlaying : TvEvent

    data class Volume(val percent: Int) : TvEvent

    /** Whether YouTube (or SmartTube) is open on the TV. */
    data class Presence(val open: Boolean) : TvEvent
}

private val BASE_URL = "https://m.youtube.com/api/lounge/".toHttpUrl()

private class LoungeHttpException(val code: Int, path: String) : IOException("HTTP $code from $path")

private fun formOf(fields: Map<String, String>) = FormBody.Builder()
    .apply { fields.forEach { (name, value) -> add(name, value) } }
    .build()

private fun Response.orThrow(): Response {
    if (isSuccessful) return this
    close()
    throw LoungeHttpException(code, request.url.encodedPath)
}

private fun OkHttpClient.postForJson(path: String, fields: Map<String, String>): JSONObject {
    val request = Request.Builder().url(BASE_URL.resolve(path)!!).post(formOf(fields)).build()
    return newCall(request).execute().orThrow().use {
        try {
            JSONObject(it.body!!.string())
        } catch (e: JSONException) {
            throw IOException("Unexpected answer from $path", e)
        }
    }
}

/** Finds the TV showing this code, or null if none does. Blocking. */
fun pairWithTv(code: String): Tv? {
    val answer = try {
        OkHttpClient().postForJson("pairing/get_screen", mapOf("pairing_code" to code.filter(Char::isDigit)))
    } catch (e: LoungeHttpException) {
        if (e.code == 404) return null
        throw e
    }
    val screen = answer.optJSONObject("screen") ?: return null
    return Tv(screen.getString("screenId"), screen.optString("name").ifEmpty { "TV" })
}

/**
 * The phone's side of "Lounge", the protocol YouTube's own app uses to control a
 * TV linked by code. It isn't documented; this follows the pyytlounge library and
 * SmartTube's source, which implements the TV's side.
 *
 * Everything goes through YouTube's servers, not the local network: commands are
 * POSTed, and the TV's events arrive on a response that is kept open. Both belong
 * to a session (SID) which either end can lose, hence the reopening below.
 *
 * All methods block. [onEvent] is called on whichever thread is reading.
 */
class LoungeSession(
    private val tv: Tv,
    private val deviceName: String,
    private val deviceId: String,
    private val onEvent: (TvEvent) -> Unit,
) {
    // The server sends a no-op about every 30 seconds, so silence means a dead connection.
    private val http = OkHttpClient.Builder().readTimeout(90, TimeUnit.SECONDS).build()

    private var token = ""
    private var sid = ""
    private var gsessionId = ""
    private var requestId = 0
    private var commandsSent = 0
    @Volatile private var lastEventId = 0

    @Volatile private var closed = false
    @Volatile private var openStream: Call? = null

    /** Joins the TV's session. */
    @Synchronized
    fun open() {
        // Tokens expire after two weeks, so rather than keep one, ask for a fresh one.
        token = try {
            http.postForJson("pairing/get_lounge_token_batch", mapOf("screen_ids" to tv.screenId))
                .getJSONArray("screens").getJSONObject(0).getString("loungeToken")
        } catch (e: JSONException) {
            throw IOException("The TV is no longer paired", e)
        }
        sid = ""
        gsessionId = ""
        lastEventId = 0
        requestId = 1
        commandsSent = 0

        val url = bindUrl()
            .addQueryParameter("RID", requestId.toString())
            .addQueryParameter("CVER", "1")
            .addQueryParameter("auth_failure_option", "send_error")
            .build()
        val body = formOf(
            mapOf(
                "app" to "web",
                "mdx-version" to "3",
                "name" to deviceName,
                "id" to deviceId,
                "device" to "REMOTE_CONTROL",
                "capabilities" to "que,dsdtr,atp",
                "magnaKey" to "cloudPairedDevice",
                "ui" to "false",
                "theme" to "cl",
                "loungeIdToken" to token,
            )
        )
        http.newCall(Request.Builder().url(url).post(body).build()).execute().orThrow().use {
            readEvents(it.body!!.charStream().buffered())
        }
        if (sid.isEmpty() || gsessionId.isEmpty()) throw IOException("No session in the answer")
    }

    @Synchronized
    fun send(command: String, params: Map<String, String> = emptyMap()) {
        try {
            post(command, params)
        } catch (e: LoungeHttpException) {
            // The session is gone (or its token expired): start another and repeat.
            open()
            post(command, params)
        }
    }

    private fun post(command: String, params: Map<String, String>) {
        requestId++
        val fields = linkedMapOf("count" to "1", "ofs" to commandsSent.toString(), "req0__sc" to command)
        params.forEach { (name, value) -> fields["req0_$name"] = value }
        val url = sessionUrl().addQueryParameter("RID", requestId.toString()).build()
        http.newCall(Request.Builder().url(url).post(formOf(fields)).build()).execute().orThrow().close()
        commandsSent++
    }

    /**
     * Delivers events until [close], reconnecting as needed: the server ends the
     * response every few minutes by design, and phones change networks. Throws
     * once it has failed for about half a minute.
     */
    fun listen() {
        var failures = 0
        while (!closed) {
            val startedAt = System.nanoTime()
            val error = try {
                readStream()
                null
            } catch (e: LoungeHttpException) {
                try {
                    open()
                    null
                } catch (e: IOException) {
                    e
                }
            } catch (e: IOException) {
                e
            }
            if (closed) return

            val wasBrief = System.nanoTime() - startedAt < TimeUnit.SECONDS.toNanos(5)
            if (error == null && !wasBrief) {
                failures = 0
                continue
            }
            if (++failures > MAX_FAILURES) throw error ?: IOException("The connection keeps closing")
            Thread.sleep(1000L shl minOf(failures - 1, 3))
        }
    }

    private fun readStream() {
        val url = synchronized(this) {
            sessionUrl()
                .addQueryParameter("RID", "rpc")
                .addQueryParameter("CI", "0")
                .addQueryParameter("TYPE", "xmlhttp")
                .build()
        }
        val call = http.newCall(Request.Builder().url(url).build())
        openStream = call
        if (closed) return
        call.execute().orThrow().use { readEvents(it.body!!.charStream().buffered()) }
    }

    /** Leaves the session. The TV goes on with whatever it's playing. */
    fun close() {
        closed = true
        openStream?.cancel()
        synchronized(this) {
            if (sid.isEmpty()) return
            requestId++
            val url = sessionUrl().addQueryParameter("RID", requestId.toString()).build()
            val body = formOf(
                mapOf(
                    "ui" to "",
                    "TYPE" to "terminate",
                    "clientDisconnectReason" to "MDX_SESSION_DISCONNECT_REASON_DISCONNECTED_BY_USER",
                )
            )
            http.newCall(Request.Builder().url(url).post(body).build()).execute().close()
        }
    }

    private fun bindUrl(): HttpUrl.Builder =
        BASE_URL.resolve("bc/bind")!!.newBuilder().addQueryParameter("VER", "8")

    private fun sessionUrl(): HttpUrl.Builder = bindUrl()
        .addQueryParameter("v", "2")
        .addQueryParameter("device", "REMOTE_CONTROL")
        .addQueryParameter("app", "youtube-desktop")
        .addQueryParameter("name", deviceName)
        .addQueryParameter("loungeIdToken", token)
        .addQueryParameter("SID", sid)
        .addQueryParameter("gsessionid", gsessionId)
        .addQueryParameter("AID", lastEventId.toString())

    /** Reads chunks of the form "<length>\n[[id,[type,args...]],...]" until the response ends. */
    private fun readEvents(reader: BufferedReader) {
        while (true) {
            val length = (reader.readLine() ?: return).trim().toIntOrNull() ?: continue
            val chunk = CharArray(length)
            var filled = 0
            while (filled < length) {
                val read = reader.read(chunk, filled, length - filled)
                if (read < 0) return
                filled += read
            }
            try {
                val events = JSONArray(String(chunk))
                for (i in 0 until events.length()) {
                    val event = events.getJSONArray(i)
                    lastEventId = event.getInt(0)
                    handle(event.getJSONArray(1))
                }
            } catch (e: JSONException) {
                throw IOException("Unexpected event from the TV", e)
            }
        }
    }

    private fun handle(event: JSONArray) {
        val args = event.optJSONObject(1) ?: JSONObject()
        when (event.getString(0)) {
            "c" -> sid = event.getString(1)
            "S" -> gsessionId = event.getString(1)
            "loungeStatus" -> {
                val devices = JSONArray(args.optString("devices", "[]"))
                val open = (0 until devices.length()).any {
                    devices.getJSONObject(it).optString("type") == "LOUNGE_SCREEN"
                }
                onEvent(TvEvent.Presence(open))
            }
            "loungeScreenDisconnected" -> onEvent(TvEvent.Presence(false))
            "nowPlaying" -> {
                val videoId = args.optString("videoId")
                onEvent(if (videoId.isEmpty()) TvEvent.NothingPlaying else playback(videoId, args))
            }
            "onStateChange" -> onEvent(playback(null, args))
            "onVolumeChanged" -> onEvent(TvEvent.Volume(args.optInt("volume")))
        }
    }

    private fun playback(videoId: String?, args: JSONObject) = TvEvent.Playback(
        videoId = videoId,
        playing = args.optInt("state") in PLAYING_STATES,
        positionMs = args.milliseconds("currentTime"),
        durationMs = args.milliseconds("duration"),
    )

    /** The TV sends numbers as strings, in seconds, and negative ones for "unknown". */
    private fun JSONObject.milliseconds(name: String): Long =
        ((optString(name).toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(0)

    private companion object {
        const val MAX_FAILURES = 6

        /** Playing, buffering, and playing an ad. */
        val PLAYING_STATES = setOf(1, 3, 1081)
    }
}
