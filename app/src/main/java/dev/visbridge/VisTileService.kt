package dev.visbridge

import android.Manifest
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat

class VisTileService : TileService() {

    private val listener: (VisService.Snapshot) -> Unit = { snap ->
        updateTileState(snap)
    }

    override fun onStartListening() {
        super.onStartListening()
        VisService.addListener(listener)
    }

    override fun onStopListening() {
        VisService.removeListener(listener)
        super.onStopListening()
    }

    override fun onClick() {
        super.onClick()
        if (VisService.current.running) {
            val stop = Intent(this, VisService::class.java).apply {
                action = VisService.ACTION_STOP
            }
            startService(stop)
            return
        }

        val prefs = getSharedPreferences(VisService.PREFS_NAME, MODE_PRIVATE)
        val savedMode = prefs.getString(VisService.KEY_MODE, VisService.Mode.VISUALIZER.name)
        val hasMic = ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED

        if (savedMode == VisService.Mode.VISUALIZER.name && hasMic) {
            try {
                val svc = Intent(this, VisService::class.java).apply {
                    action = VisService.ACTION_START_VISUALIZER
                }
                ContextCompat.startForegroundService(this, svc)
                return
            } catch (_: Exception) {
            }
        }

        val open = Intent(this, MainActivity::class.java).apply {
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (Build.VERSION.SDK_INT >= 34) {
            val pi = PendingIntent.getActivity(
                this,
                2,
                open,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            startActivityAndCollapse(pi)
        } else {
            @Suppress("DEPRECATION")
            startActivityAndCollapse(open)
        }
    }

    private fun updateTileState(snap: VisService.Snapshot) {
        val tile = qsTile ?: return
        tile.state = if (snap.running) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.tile_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = when {
                snap.running && snap.mode == VisService.Mode.VISUALIZER -> getString(R.string.mode_visualizer)
                snap.running && snap.mode == VisService.Mode.CAPTURE -> getString(R.string.mode_capture)
                else -> getString(R.string.status_stopped)
            }
        }
        tile.updateTile()
    }
}
