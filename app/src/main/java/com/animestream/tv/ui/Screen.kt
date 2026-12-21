package com.animestream.tv.ui

import android.content.Context
import android.content.Intent
import android.view.View
import com.animestream.tv.data.AnimeRecord

/** The navigation contract for the four top-level tabs hosted by [MainActivity]. */
interface Screen {
    val view: View
    fun onShown()
    fun onHidden()
    fun focusInitial()

    /** Called when the hosting activity resumes while this screen is the visible tab. */
    fun onResumed() = Unit
}

/** Opens an anime's detail screen; the record travels as JSON in the Intent. */
fun openDetail(context: Context, record: AnimeRecord) {
    val intent = Intent(context, DetailActivity::class.java)
    intent.putExtra(DetailActivity.EXTRA_RECORD, record.toJson())
    context.startActivity(intent)
}
