package com.scott.walkie

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import kotlin.concurrent.thread

/**
 * Captures 16 kHz mono PCM16 and plays the same format. One interactive call
 * uses speakerphone so the phone works like a handheld radio.
 */
class AudioEngine(context: Context) {
    private val audioManager = context.applicationContext.getSystemService(AudioManager::class.java)

    @Volatile
    private var capturing = false

    @Volatile
    private var playing = false

    private var record: AudioRecord? = null
    private var recordThread: Thread? = null
    private var track: AudioTrack? = null

    @SuppressLint("MissingPermission")
    @Synchronized
    fun startCapture(onFrame: (ByteArray) -> Unit): Boolean {
        if (capturing) return true
        return try {
            val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL_IN, ENCODING)
            if (minBuffer <= 0) return false
            val recorder = AudioRecord(
                MediaRecorder.AudioSource.VOICE_COMMUNICATION,
                SAMPLE_RATE,
                CHANNEL_IN,
                ENCODING,
                maxOf(minBuffer, FRAME_BYTES * 8),
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                recorder.release()
                return false
            }
            enterCallMode()
            recorder.startRecording()
            record = recorder
            capturing = true
            recordThread = thread(name = "walkie-capture") {
                val buffer = ByteArray(FRAME_BYTES)
                try {
                    while (capturing) {
                        val count = recorder.read(buffer, 0, buffer.size)
                        if (count > 0) {
                            onFrame(if (count == buffer.size) buffer.copyOf() else buffer.copyOf(count))
                        } else if (count < 0) {
                            break
                        }
                    }
                } catch (_: Exception) {
                    // Stop capture on any read error; the UI will return to idle.
                } finally {
                    runCatching { recorder.stop() }
                    runCatching { recorder.release() }
                }
            }
            true
        } catch (_: Exception) {
            runCatching { record?.release() }
            record = null
            capturing = false
            leaveCallModeIfIdle()
            false
        }
    }

    @Synchronized
    fun stopCapture() {
        stopCaptureInternal()
        leaveCallModeIfIdle()
    }

    @Synchronized
    fun startPlayback(): Boolean {
        if (playing) return true
        return try {
            val minBuffer = AudioTrack.getMinBufferSize(SAMPLE_RATE, CHANNEL_OUT, ENCODING)
            if (minBuffer <= 0) return false
            val audioTrack = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(ENCODING)
                        .setSampleRate(SAMPLE_RATE)
                        .setChannelMask(CHANNEL_OUT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minBuffer, FRAME_BYTES * 12))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            if (audioTrack.state != AudioTrack.STATE_INITIALIZED) {
                audioTrack.release()
                return false
            }
            enterCallMode()
            audioTrack.play()
            track = audioTrack
            playing = true
            true
        } catch (_: Exception) {
            playing = false
            leaveCallModeIfIdle()
            false
        }
    }

    fun playFrame(frame: ByteArray) {
        if (!playing) return
        val current = track ?: return
        runCatching { current.write(frame, 0, frame.size, AudioTrack.WRITE_BLOCKING) }
    }

    @Synchronized
    fun stopPlayback() {
        stopPlaybackInternal()
        leaveCallModeIfIdle()
    }

    @Synchronized
    fun stopAll() {
        stopCaptureInternal()
        stopPlaybackInternal()
        leaveCallModeIfIdle()
    }

    private fun stopCaptureInternal() {
        if (!capturing) return
        capturing = false
        val worker = recordThread
        recordThread = null
        record = null
        if (worker != null && worker !== Thread.currentThread()) runCatching { worker.join(500) }
    }

    private fun stopPlaybackInternal() {
        if (!playing && track == null) return
        playing = false
        val current = track
        track = null
        if (current != null) {
            runCatching { current.pause() }
            runCatching { current.flush() }
            runCatching { current.stop() }
            runCatching { current.release() }
        }
    }

    private fun enterCallMode() {
        runCatching {
            audioManager.mode = AudioManager.MODE_IN_COMMUNICATION
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = true
        }
    }

    private fun leaveCallModeIfIdle() {
        if (capturing || playing) return
        runCatching {
            @Suppress("DEPRECATION")
            audioManager.isSpeakerphoneOn = false
            audioManager.mode = AudioManager.MODE_NORMAL
        }
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_BYTES = 640
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        private const val CHANNEL_IN = AudioFormat.CHANNEL_IN_MONO
        private const val CHANNEL_OUT = AudioFormat.CHANNEL_OUT_MONO
    }
}
