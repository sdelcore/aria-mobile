package com.aria.app.recording

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.aria.app.MainActivity
import com.aria.app.data.repository.AudioRecordingRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/**
 * Foreground service for audio recording.
 * Allows recording to continue when the app is backgrounded or screen is off.
 */
class AudioRecordingService : Service() {

    companion object {
        private const val NOTIFICATION_ID = 1001
        private const val CHANNEL_ID = "audio_recording_channel"

        const val ACTION_START_RECORDING = "com.aria.app.START_RECORDING"
        const val ACTION_STOP_RECORDING = "com.aria.app.STOP_RECORDING"
        const val EXTRA_VAULT_URI = "vault_uri"

        /**
         * Start recording via the service.
         */
        fun startRecording(context: Context) {
            val intent = Intent(context, AudioRecordingService::class.java).apply {
                action = ACTION_START_RECORDING
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(intent)
            } else {
                context.startService(intent)
            }
        }

        /**
         * Stop recording and save to vault.
         */
        fun stopRecording(context: Context, vaultUri: Uri) {
            val intent = Intent(context, AudioRecordingService::class.java).apply {
                action = ACTION_STOP_RECORDING
                putExtra(EXTRA_VAULT_URI, vaultUri.toString())
            }
            context.startService(intent)
        }
    }

    private val binder = RecordingBinder()
    private lateinit var audioRecordingRepository: AudioRecordingRepository
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var durationUpdateJob: Job? = null

    // Recording state exposed to UI
    private val _isRecording = MutableStateFlow(false)
    val isRecording: StateFlow<Boolean> = _isRecording.asStateFlow()

    private val _recordingDurationSeconds = MutableStateFlow(0)
    val recordingDurationSeconds: StateFlow<Int> = _recordingDurationSeconds.asStateFlow()

    private val _lastRecordingResult = MutableStateFlow<RecordingResult?>(null)
    val lastRecordingResult: StateFlow<RecordingResult?> = _lastRecordingResult.asStateFlow()

    inner class RecordingBinder : Binder() {
        fun getService(): AudioRecordingService = this@AudioRecordingService
    }

    override fun onCreate() {
        super.onCreate()
        audioRecordingRepository = AudioRecordingRepository(applicationContext)
        createNotificationChannel()
    }

    override fun onBind(intent: Intent?): IBinder = binder

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_START_RECORDING -> handleStartRecording()
            ACTION_STOP_RECORDING -> {
                val vaultUriString = intent.getStringExtra(EXTRA_VAULT_URI)
                if (vaultUriString != null) {
                    handleStopRecording(Uri.parse(vaultUriString))
                }
            }
        }
        return START_STICKY
    }

    private fun handleStartRecording() {
        if (_isRecording.value) return

        val result = audioRecordingRepository.startRecording()
        result.onSuccess {
            _isRecording.value = true
            _recordingDurationSeconds.value = 0
            _lastRecordingResult.value = null

            // Start foreground with notification
            val notification = createRecordingNotification(0)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }

            // Start duration update loop
            startDurationUpdates()
        }.onFailure { error ->
            _lastRecordingResult.value = RecordingResult.Error(error.message ?: "Failed to start recording")
            stopSelf()
        }
    }

    private fun handleStopRecording(vaultUri: Uri) {
        if (!_isRecording.value) {
            stopSelf()
            return
        }

        serviceScope.launch {
            val result = audioRecordingRepository.stopRecording(vaultUri)
            result.onSuccess { filename ->
                _lastRecordingResult.value = RecordingResult.Success(filename)
            }.onFailure { error ->
                _lastRecordingResult.value = RecordingResult.Error(error.message ?: "Failed to save recording")
            }

            _isRecording.value = false
            durationUpdateJob?.cancel()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun startDurationUpdates() {
        durationUpdateJob?.cancel()
        durationUpdateJob = serviceScope.launch {
            while (_isRecording.value) {
                delay(1000)
                val duration = audioRecordingRepository.getRecordingDurationSeconds()
                _recordingDurationSeconds.value = duration

                // Update notification with current duration
                val notification = createRecordingNotification(duration)
                val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                notificationManager.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "Audio Recording",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "Shows when audio recording is in progress"
                setShowBadge(false)
            }
            val notificationManager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            notificationManager.createNotificationChannel(channel)
        }
    }

    private fun createRecordingNotification(durationSeconds: Int): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val stopIntent = Intent(this, AudioRecordingService::class.java).apply {
            action = ACTION_STOP_RECORDING
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            1,
            stopIntent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val durationText = formatDuration(durationSeconds)

        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle("Recording Audio")
            .setContentText("Duration: $durationText")
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setOngoing(true)
            .setContentIntent(pendingIntent)
            .addAction(android.R.drawable.ic_media_pause, "Stop", stopPendingIntent)
            .build()
    }

    private fun formatDuration(seconds: Int): String {
        val hours = seconds / 3600
        val minutes = (seconds % 3600) / 60
        val secs = seconds % 60
        return if (hours > 0) {
            String.format("%d:%02d:%02d", hours, minutes, secs)
        } else {
            String.format("%02d:%02d", minutes, secs)
        }
    }

    override fun onDestroy() {
        durationUpdateJob?.cancel()
        if (audioRecordingRepository.isRecording()) {
            audioRecordingRepository.cancelRecording()
        }
        super.onDestroy()
    }

    /**
     * Clear the last recording result (call after UI has displayed it).
     */
    fun clearLastResult() {
        _lastRecordingResult.value = null
    }
}

/**
 * Result of a recording operation.
 */
sealed class RecordingResult {
    data class Success(val filename: String) : RecordingResult()
    data class Error(val message: String) : RecordingResult()
}
