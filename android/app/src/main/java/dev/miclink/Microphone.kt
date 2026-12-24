package dev.miclink

import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder

internal class Microphone : Capture {
    private val recorder: AudioRecord

    @android.annotation.SuppressLint("MissingPermission")
    constructor() {
        val mono = AudioFormat.CHANNEL_IN_MONO
        val pcm = AudioFormat.ENCODING_PCM_16BIT
        val min = AudioRecord.getMinBufferSize(48000, mono, pcm)
        check(min > 0)
        recorder = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION,
            48000, mono, pcm, maxOf(min, 3840))
        try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
        } catch (e: Exception) {
            recorder.release()
            throw e
        }
    }

    override fun read(frame: ShortArray) {
        check(recorder.read(frame, 0, frame.size, AudioRecord.READ_BLOCKING) == frame.size)
    }

    override fun close() = recorder.release()
}
