package io.simplytv.ui

import android.view.KeyEvent
import android.view.View

/**
 * A live part of a home style (video previews, lineups): started while the home is visible,
 * stopped (decoders and connections freed) when it is hidden.
 */
internal interface HomeFeature {
    fun start()
    fun stop()
    fun close() = stop()

    /** CH+/CH- (and their remote equivalents) while [focus] is focused; true if handled. */
    fun zap(focus: View?, delta: Int): Boolean = false

    /** Called every 15 s while visible: refresh programme texts and progress bars. */
    fun tick() {}

    companion object {
        /** +1 / -1 for the keys that change the channel, 0 for other keys. */
        fun channelDelta(keyCode: Int): Int = when (keyCode) {
            KeyEvent.KEYCODE_CHANNEL_UP, KeyEvent.KEYCODE_PAGE_UP, KeyEvent.KEYCODE_MEDIA_NEXT -> 1
            KeyEvent.KEYCODE_CHANNEL_DOWN, KeyEvent.KEYCODE_PAGE_DOWN, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> -1
            else -> 0
        }
    }
}
