package com.lyricssync.app

import android.app.Activity
import android.app.AlertDialog
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Intent
import android.os.Build
import com.lyricssync.app.widget.LyricsWidgetProvider

/** Pins the lyrics widget and explains where to find it on older launchers. */
object WidgetHelper {

    fun showPinDialog(activity: Activity) {
        AlertDialog.Builder(activity)
            .setTitle("Home screen widget")
            .setMessage(
                "The widget shows the song and the line being sung. On Android 8 and newer you can " +
                    "add it right here; on older launchers long-press the home screen and pick Widgets → " +
                    "Lyrics Sync."
            )
            .setNegativeButton("Close", null)
            .setPositiveButton("Add to home screen") { _, _ -> requestPin(activity) }
            .show()
    }

    private fun requestPin(activity: Activity) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val manager = AppWidgetManager.getInstance(activity) ?: return
        val provider = ComponentName(activity, LyricsWidgetProvider::class.java)
        if (!manager.isRequestPinAppWidgetSupported) return
        manager.requestPinAppWidget(provider, null, null)
    }
}
