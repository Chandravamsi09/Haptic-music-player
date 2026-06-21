package com.example

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

// Track metadata representation
data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val durationMs: Int,
    val uriPath: String,
    val isLocal: Boolean
)

// Structural state class for clean MVVM/Compose collection
data class PlaybackState(
    val currentTrack: Track? = null,
    val isPlaying: Boolean = false,
    val progressMs: Int = 0,
    val durationMs: Int = 0
)

class PlaybackService : Service() {
    companion object {
        private const val TAG = "PlaybackService"
        private const val CHANNEL_ID = "playback_haptic_channel"
        private const val NOTIFICATION_ID = 4321
    }

    private val binder = LocalBinder()
    private var mediaPlayer: MediaPlayer? = null
    lateinit var hapticEngine: HapticEngine
        private set

    // State flows representing actual media state
    private val _playbackState = MutableStateFlow(PlaybackState())
    val playbackState = _playbackState.asStateFlow()

    private val serviceScope = CoroutineScope(Dispatchers.Main + Job())
    private var progressTrackingJob: Job? = null

    inner class LocalBinder : Binder() {
        fun getService(): PlaybackService = this@PlaybackService
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "CREATING PlaybackService...")
        hapticEngine = HapticEngine(applicationContext)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder {
        Log.d(TAG, "BINDING PlaybackService")
        return binder
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "onStartCommand received")
        return START_NOT_STICKY
    }

    fun playTrack(track: Track) {
        stopTrack()

        try {
            mediaPlayer = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .build()
                )
                
                if (track.isLocal) {
                    setDataSource(applicationContext, Uri.parse(track.uriPath))
                } else {
                    setDataSource(track.uriPath)
                }

                setOnPreparedListener { mp ->
                    mp.start()
                    val audioSessionId = mp.audioSessionId
                    Log.d(TAG, "MediaPlayer prepared. Session ID: $audioSessionId")
                    
                    // Direct attachment of visualizer analytics inside haptic engine
                    hapticEngine.start(audioSessionId)

                    _playbackState.update {
                        it.copy(
                            currentTrack = track,
                            isPlaying = true,
                            durationMs = mp.duration,
                            progressMs = 0
                        )
                    }

                    // Foreground notification required for mediaPlayback
                    showForegroundNotification(track, isPlaying = true)
                    startProgressTracking()
                }

                setOnCompletionListener {
                    hapticEngine.stop()
                    _playbackState.update {
                        it.copy(isPlaying = false, progressMs = 0)
                    }
                    stopProgressTracking()
                    stopForeground(STOP_FOREGROUND_DETACH)
                }

                setOnErrorListener { _, what, extra ->
                    Log.e(TAG, "MediaPlayer Error: what = $what, extra = $extra")
                    hapticEngine.stop()
                    stopProgressTracking()
                    false
                }

                prepareAsync()
            }
        } catch (e: Exception) {
            Log.e(TAG, "Error seeking track playback: ${e.message}", e)
        }
    }

    fun pauseTrack() {
        mediaPlayer?.let { mp ->
            if (mp.isPlaying) {
                mp.pause()
                hapticEngine.stop()
                _playbackState.update { it.copy(isPlaying = false) }
                stopProgressTracking()

                // Demote foreground notification
                val currentTrack = _playbackState.value.currentTrack
                if (currentTrack != null) {
                    showForegroundNotification(currentTrack, isPlaying = false)
                }
                stopForeground(STOP_FOREGROUND_DETACH)
            }
        }
    }

    fun resumeTrack() {
        mediaPlayer?.let { mp ->
            if (!mp.isPlaying) {
                mp.start()
                val currentTrack = _playbackState.value.currentTrack
                
                hapticEngine.start(mp.audioSessionId)
                _playbackState.update { it.copy(isPlaying = true) }
                
                if (currentTrack != null) {
                    showForegroundNotification(currentTrack, isPlaying = true)
                }
                startProgressTracking()
            }
        }
    }

    fun seekTo(positionMs: Int) {
        mediaPlayer?.let { mp ->
            try {
                mp.seekTo(positionMs)
                _playbackState.update { it.copy(progressMs = positionMs) }
            } catch (e: Exception) {
                Log.e(TAG, "Error seeking: ${e.message}")
            }
        }
    }

    fun stopTrack() {
        hapticEngine.stop()
        stopProgressTracking()
        try {
            mediaPlayer?.apply {
                if (isPlaying) {
                    stop()
                }
                release()
            }
            mediaPlayer = null
        } catch (e: Exception) {
            Log.e(TAG, "Error releasing MediaPlayer: ${e.message}")
        }
        _playbackState.update { PlaybackState() }
        stopForeground(STOP_FOREGROUND_REMOVE)
    }

    private fun startProgressTracking() {
        stopProgressTracking()
        progressTrackingJob = serviceScope.launch {
            while (true) {
                mediaPlayer?.let { mp ->
                    if (mp.isPlaying) {
                        _playbackState.update { it.copy(progressMs = mp.currentPosition) }
                    }
                }
                delay(100L) // Scan fast for high progress fluid rendering
            }
        }
    }

    private fun stopProgressTracking() {
        progressTrackingJob?.cancel()
        progressTrackingJob = null
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Haptic Beats Playback Channel",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Background running media player sync service"
            }
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.createNotificationChannel(channel)
        }
    }

    private fun showForegroundNotification(track: Track, isPlaying: Boolean) {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(track.title)
            .setContentText(track.artist)
            .setOngoing(isPlaying)
            .setContentIntent(pendingIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start service run in foreground context: ${e.message}")
        }
    }

    override fun onDestroy() {
        stopTrack()
        super.onDestroy()
        Log.d(TAG, "PlaybackService destroyed.")
    }
}
