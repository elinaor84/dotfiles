package dev.paddock.alerts

import android.content.Intent
import androidx.core.net.toUri
import dev.paddock.rex.PaneId

/** A pane on one of the computers, as notifications pass it along. */
data class PaneAddress(val host: String, val pane: PaneId) {
    fun into(intent: Intent): Intent = intent
        // The data sets apart the intents of two panes, which extras alone would not.
        .setData("paddock://pane/${pane.block}".toUri())
        .putExtra("host", host).putExtra("session", pane.session).putExtra("block", pane.block)

    companion object {
        fun from(intent: Intent): PaneAddress? {
            val session = intent.getStringExtra("session") ?: return null
            val block = intent.getStringExtra("block") ?: return null
            return PaneAddress(intent.getStringExtra("host") ?: return null, PaneId(session, block))
        }
    }
}
