package com.cleantuber.app.player

import android.content.Intent
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.DefaultMediaNotificationProvider
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.cleantuber.app.CleanTuberApp
import com.cleantuber.app.R

/**
 * Media3 MediaSessionService enabling background audio playback and system media notification controls
 * with working Previous and Next buttons wired to CleanTuber's history stack and related queue.
 */
@OptIn(UnstableApi::class)
class CleanTuberPlaybackService : MediaSessionService() {

    private var mediaSession: MediaSession? = null
    private var lastNotificationMediaId: String? = null
    private var lastNotificationIsPlaying: Boolean? = null
    private var lastNotificationPlaybackState: Int = Player.STATE_IDLE
    private var lastNotificationAtMs: Long = 0L

    override fun onCreate() {
        super.onCreate()
        val notificationProvider = DefaultMediaNotificationProvider.Builder(this)
            .setChannelName(R.string.playback_notification_channel_name)
            .build()
        setMediaNotificationProvider(notificationProvider)

        val app = application as CleanTuberApp
        val basePlayer = app.playerManager.getOrCreatePlayer()
        val sessionPlayer = object : ForwardingPlayer(basePlayer) {
            override fun getAvailableCommands(): Player.Commands {
                return super.getAvailableCommands().buildUpon()
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS)
                    .add(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM)
                    .add(Player.COMMAND_SEEK_TO_NEXT)
                    .add(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM)
                    .build()
            }

            override fun isCommandAvailable(command: Int): Boolean {
                return when (command) {
                    Player.COMMAND_SEEK_TO_PREVIOUS,
                    Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
                    Player.COMMAND_SEEK_TO_NEXT,
                    Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM -> true
                    else -> super.isCommandAvailable(command)
                }
            }

            override fun hasPreviousMediaItem(): Boolean =
                app.playerManager.uiState.value.hasPrevious || super.hasPreviousMediaItem()

            override fun hasNextMediaItem(): Boolean =
                app.playerManager.uiState.value.currentVideo?.relatedVideos?.isNotEmpty() == true ||
                    super.hasNextMediaItem()

            override fun seekToPrevious() {
                if (app.playerManager.uiState.value.hasPrevious && currentPosition < 5_000L) {
                    app.playerManager.playPrevious()
                } else {
                    seekTo(0L)
                }
            }

            override fun seekToPreviousMediaItem() {
                if (app.playerManager.uiState.value.hasPrevious) {
                    app.playerManager.playPrevious()
                } else {
                    seekTo(0L)
                }
            }

            override fun seekToNext() {
                if (app.playerManager.uiState.value.currentVideo?.relatedVideos?.isNotEmpty() == true) {
                    app.playerManager.playNextRelated()
                } else {
                    super.seekToNext()
                }
            }

            override fun seekToNextMediaItem() {
                if (app.playerManager.uiState.value.currentVideo?.relatedVideos?.isNotEmpty() == true) {
                    app.playerManager.playNextRelated()
                } else {
                    super.seekToNextMediaItem()
                }
            }
        }
        mediaSession = MediaSession.Builder(this, sessionPlayer)
            .setId("CleanTuberSession")
            .build()
    }

    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val player = session.player
        val mediaId = player.currentMediaItem?.mediaId
        val isPlaying = player.isPlaying
        val playbackState = player.playbackState
        val now = SystemClock.elapsedRealtime()
        val isUnchanged = mediaId == lastNotificationMediaId &&
            isPlaying == lastNotificationIsPlaying &&
            playbackState == lastNotificationPlaybackState
        if (!startInForegroundRequired && isUnchanged && now - lastNotificationAtMs < NOTIFICATION_UPDATE_THROTTLE_MS) {
            return
        }
        lastNotificationMediaId = mediaId
        lastNotificationIsPlaying = isPlaying
        lastNotificationPlaybackState = playbackState
        lastNotificationAtMs = now
        super.onUpdateNotification(session, startInForegroundRequired)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? {
        return mediaSession
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val player = mediaSession?.player
        if (player == null ||
            !player.playWhenReady ||
            player.mediaItemCount == 0 ||
            player.playbackState == Player.STATE_ENDED
        ) {
            pauseAllPlayersAndStopSelf()
        }
    }

    override fun onDestroy() {
        mediaSession?.run {
            release()
            mediaSession = null
        }
        super.onDestroy()
    }

    companion object {
        private const val NOTIFICATION_UPDATE_THROTTLE_MS = 1_000L
    }
}
