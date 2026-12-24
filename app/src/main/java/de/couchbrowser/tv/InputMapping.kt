package de.couchbrowser.tv

import android.view.KeyEvent

internal enum class ColorAction { MENU, RELOAD, NAV_MODE, PLAYER }

internal object InputMapping {
    fun colorAction(keyCode: Int): ColorAction? = when (keyCode) {
        KeyEvent.KEYCODE_PROG_RED -> ColorAction.MENU
        KeyEvent.KEYCODE_PROG_GREEN -> ColorAction.RELOAD
        KeyEvent.KEYCODE_PROG_YELLOW -> ColorAction.NAV_MODE
        KeyEvent.KEYCODE_PROG_BLUE -> ColorAction.PLAYER
        else -> null
    }
}
