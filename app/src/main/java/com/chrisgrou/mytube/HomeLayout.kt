package com.chrisgrou.mytube

import androidx.annotation.StringRes

/** How the videos on YouTube's home page are shown; styled in FeedScript.kt by [id]. */
enum class HomeLayout(val id: String, @StringRes val label: Int) {
    CARDS("cards", R.string.home_layout_cards),
    LIST("list", R.string.home_layout_list);

    companion object {
        fun fromId(id: String?): HomeLayout = entries.firstOrNull { it.id == id } ?: CARDS
    }
}
