package android.app

import android.content.Context
import android.os.LocaleList
import android.view.Window

/**
 * Desktop stand-in. The app-wide [Context.app] is the one "activity", so shared code that asks the
 * activity to [recreate] itself (after a language change) reaches the desktop window.
 */
open class Activity : Context() {
    val window: Window = Window()

    /** Android rebuilds the screen; the desktop window re-reads the app's language instead. */
    fun recreate() {
        onRecreate()
    }

    companion object {
        /** Set by the desktop window. */
        @Volatile
        var onRecreate: () -> Unit = {}
    }
}

/** Desktop stand-in so Android 13+ code paths compile; desktop takes the pre-13 paths (SDK_INT is 0). */
class LocaleManager {
    var applicationLocales: LocaleList = LocaleList.getEmptyLocaleList()
}
