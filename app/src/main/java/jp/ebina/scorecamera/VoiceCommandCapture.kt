package jp.ebina.scorecamera

import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.ParcelFileDescriptor
import android.system.Os
import android.system.OsConstants
import androidx.annotation.RequiresApi
import java.io.FileOutputStream

internal class VoiceCommandCapture {
    @Volatile
    private var stopped = false

    fun stop() {
        stopped = true
    }

    @SuppressLint("MissingPermission") // VoiceScoreActivity grants RECORD_AUDIO before enabling input.
    @RequiresApi(Build.VERSION_CODES.TIRAMISU)
    fun capture(): ParcelFileDescriptor? {
        if (stopped) return null
        val minimum = AudioRecord.getMinBufferSize(RATE, CHANNELS, ENCODING)
        check(minimum > 0)
        val recorder = AudioRecord(
            MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE, CHANNELS, ENCODING,
            maxOf(minimum, VoiceUtteranceBuffer.FRAME_SAMPLES * Short.SIZE_BYTES * 4),
        )
        val utterance = try {
            check(recorder.state == AudioRecord.STATE_INITIALIZED)
            recorder.startRecording()
            check(recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            readUtterance(recorder)
        } finally {
            if (recorder.recordingState == AudioRecord.RECORDSTATE_RECORDING) recorder.stop()
            recorder.release()
        }

        if (stopped || utterance == null) return null
        val descriptor = Os.memfd_create("score-utterance", OsConstants.MFD_CLOEXEC)
        return FileOutputStream(descriptor).use { output ->
            output.write(utterance)
            Os.lseek(descriptor, 0L, OsConstants.SEEK_SET)
            ParcelFileDescriptor.dup(descriptor)
        }
    }

    private fun readUtterance(recorder: AudioRecord): ByteArray? {
        val buffer = VoiceUtteranceBuffer()
        val frame = ShortArray(VoiceUtteranceBuffer.FRAME_SAMPLES)
        var offset = 0
        while (!stopped) {
            val read = recorder.read(frame, offset, frame.size - offset, AudioRecord.READ_BLOCKING)
            check(read >= 0)
            offset += read
            if (offset == frame.size) {
                buffer.append(frame)?.let { return it }
                offset = 0
            }
        }
        return null
    }

    companion object {
        const val RATE = VoiceUtteranceBuffer.SAMPLE_RATE
        const val CHANNELS = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
    }
}
