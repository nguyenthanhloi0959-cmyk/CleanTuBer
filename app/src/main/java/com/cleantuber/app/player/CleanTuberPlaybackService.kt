package com.cleantuber.app.player

import android.content.Intent
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.cleantuber.app.CleanTuberApp

/**
 * Media3 MediaSessionService enabling background audio playback and system media notification controls.
 */
@OptIn(UnstableApi::class)
class CleanTuberPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as CleanTuberApp
        val player = app.playerManager.getOrCreatePlayer()
        mediaSession = MediaSession.Builder(this, player)
            .setId("CleanTuberSession")
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }
}
