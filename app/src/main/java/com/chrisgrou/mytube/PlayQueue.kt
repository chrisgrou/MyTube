package com.chrisgrou.mytube

data class QueuedVideo(val id: String, val title: String, val channel: String) {
    /** Without the playlist it may have been in, or YouTube would go on with that. */
    val url get() = "https://m.youtube.com/watch?v=$id"
}

/** What the user has put next, before whatever YouTube would play. For as long as the app is open. */
class PlayQueue(private val onChanged: () -> Unit) {

    private val videos = ArrayList<QueuedVideo>()
    val size get() = videos.size

    /** Separated by spaces, for the pages, which ask from their own threads. */
    @Volatile
    var ids = ""
        private set

    fun list(): List<QueuedVideo> = videos.toList()

    /** True if it was added, false if it was there and is now removed. */
    fun toggle(video: QueuedVideo): Boolean {
        val added = !videos.removeAll { it.id == video.id }
        if (added) videos.add(video)
        changed()
        return added
    }

    /** Takes out the first one, or the one with this [id]. */
    fun take(id: String? = null): QueuedVideo? {
        val index = if (id == null) 0 else videos.indexOfFirst { it.id == id }
        if (index !in videos.indices) return null
        return videos.removeAt(index).also { changed() }
    }

    fun clear() {
        videos.clear()
        changed()
    }

    private fun changed() {
        ids = videos.joinToString(" ") { it.id }
        onChanged()
    }
}
