package com.screenai.assistant

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.screenai.assistant.overlay.FloatingService
import com.screenai.assistant.control.ControlService

private fun TileService.openActivity(i: Intent) {
    i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    if (Build.VERSION.SDK_INT >= 34) {
        startActivityAndCollapse(PendingIntent.getActivity(this, 0, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    } else {
        @Suppress("DEPRECATION") startActivityAndCollapse(i)
    }
}

/** Quick Settings tile (the pull-down panel): turns the floating assistant on or off. */
class AssistantTile : TileService() {
    override fun onStartListening() = update()

    override fun onClick() {
        try {
            if (FloatingService.running.value) {
                FloatingService.stop(this)
            } else if (Settings.canDrawOverlays(this)) {
                FloatingService.start(this)
            } else {
                Toast.makeText(this, "Allow \"Display over other apps\" first.", Toast.LENGTH_LONG).show()
                openActivity(Intent(this, MainActivity::class.java))
            }
        } catch (t: Throwable) {
            Toast.makeText(this, "Couldn't toggle: ${t.message}", Toast.LENGTH_LONG).show()
        }
        update()
    }

    private fun update() {
        val t = qsTile ?: return
        t.state = if (FloatingService.running.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "ProtoAI"
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = if (FloatingService.running.value) "On" else "Off"
        t.updateTile()
    }

    companion object {
        fun refresh(context: Context) {
            try {
                requestListeningState(context, ComponentName(context, AssistantTile::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}

/** Quick Settings tile that opens Code Lab directly. */
class CodeLabTile : TileService() {
    override fun onStartListening() {
        val t = qsTile ?: return
        t.state = Tile.STATE_INACTIVE
        t.label = "Code Lab"
        t.updateTile()
    }

    override fun onClick() {
        openActivity(Intent(this, CodeLabActivity::class.java))
    }
}


/** Quick Settings tile for voice-starting or stopping the autonomous agent. */
class AgentTile : TileService() {
    override fun onStartListening() = update()

    override fun onClick() {
        if (ControlService.running.value) {
            ControlService.instance?.stopAgent()
        } else {
            openActivity(Intent(this, VoiceActivity::class.java).putExtra(VoiceActivity.EXTRA_PURPOSE, "agent"))
        }
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        tile.state = if (ControlService.running.value) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = "Agent Voice"
        if (Build.VERSION.SDK_INT >= 29) tile.subtitle = if (ControlService.running.value) "Running · tap to stop" else "Tap to speak a task"
        tile.updateTile()
    }
}
