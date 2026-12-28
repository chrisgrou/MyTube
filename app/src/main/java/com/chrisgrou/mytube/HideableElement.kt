package com.chrisgrou.mytube

import androidx.annotation.IdRes

/**
 * Parts of YouTube's pages that can be hidden from Settings. [id] is what
 * FeedScript.kt's HIDE_CSS knows it by.
 */
enum class HideableElement(val id: String, @IdRes val row: Int) {
    TAGS("tags", R.id.rowHideTags),
    HOME_SHORTS("home-shorts", R.id.rowHideHomeShorts),
    SHORTS_TAB("shorts-tab", R.id.rowHideShortsTab),
    COMMENTS("comments", R.id.rowHideComments),
    RELATED("related", R.id.rowHideRelated),
}
