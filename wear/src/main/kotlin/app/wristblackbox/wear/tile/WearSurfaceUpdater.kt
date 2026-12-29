package app.wristblackbox.wear.tile

import android.content.ComponentName
import android.content.Context
import androidx.wear.tiles.TileService
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import app.wristblackbox.wear.complication.WbbComplicationService

/**
 * Triggers immediate refresh of both the Wear OS Tile and Complication surfaces
 * whenever recording or off-wrist waiting state changes.
 */
fun requestWearSurfaceUpdates(context: Context) {
    val appContext = context.applicationContext
    runCatching {
        TileService.getUpdater(appContext).requestUpdate(WbbTileService::class.java)
    }
    runCatching {
        ComplicationDataSourceUpdateRequester.create(
            appContext,
            ComponentName(appContext, WbbComplicationService::class.java)
        ).requestUpdateAll()
    }
}
