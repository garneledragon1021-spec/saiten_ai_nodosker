package jp.ebina.scorecamera

import java.io.ByteArrayOutputStream
import kotlin.math.sqrt

internal class VoiceUtteranceBuffer {
    private val preRoll = ArrayDeque<ShortArray>(PRE_ROLL_FRAMES)
    private var audio: ByteArrayOutputStream? = null
    private val pcmFrame = ByteArray(FRAME_SAMPLES * Short.SIZE_BYTES)
    private var noiseLevel = 0.0
    private var calibrationFrames = 0
    private var calibrationFloor = Double.POSITIVE_INFINITY
    private var consecutiveVoice = 0
    private var trailingSilence = 0

    fun append(frame: ShortArray): ByteArray? {
        val level = sqrt(frame.sumOf { it.toLong() * it } / frame.size.toDouble())
        val current = audio
        val calibrating = calibrationFrames < CALIBRATION_FRAMES
        if (calibrating) {
            calibrationFloor = minOf(calibrationFloor, level)
            calibrationFrames++
            noiseLevel = calibrationFloor
        }
        val voiced = !calibrating && level >= maxOf(MIN_VOICE_LEVEL, noiseLevel * 3)
        if (current == null) {
            if (!calibrating && !voiced) noiseLevel = noiseLevel * 0.95 + level * 0.05
            if (preRoll.size == PRE_ROLL_FRAMES) preRoll.removeFirst()
            preRoll.addLast(frame.copyOf())
            consecutiveVoice = if (voiced) consecutiveVoice + 1 else 0
            if (consecutiveVoice >= MIN_VOICE_FRAMES) {
                audio = ByteArrayOutputStream().also { output ->
                    preRoll.forEach { writePcm(output, it) }
                    preRoll.clear()
                }
            }
            return null
        }

        writePcm(current, frame)
        trailingSilence = if (voiced) 0 else trailingSilence + 1
        return if (trailingSilence >= END_SILENCE_FRAMES || current.size() >= MAX_UTTERANCE_BYTES) {
            current.toByteArray()
        } else {
            null
        }
    }

    private fun writePcm(output: ByteArrayOutputStream, samples: ShortArray) {
        samples.forEachIndexed { index, sample ->
            pcmFrame[index * 2] = sample.toByte()
            pcmFrame[index * 2 + 1] = (sample.toInt() shr 8).toByte()
        }
        output.write(pcmFrame)
    }

    companion object {
        const val SAMPLE_RATE = 16_000
        const val FRAME_SAMPLES = SAMPLE_RATE / 50 // 20 ms
        private const val PRE_ROLL_FRAMES = 12
        private const val CALIBRATION_FRAMES = 8
        private const val MIN_VOICE_FRAMES = 4
        private const val END_SILENCE_FRAMES = 30
        private const val MIN_VOICE_LEVEL = 300.0
        private const val MAX_UTTERANCE_BYTES = SAMPLE_RATE * Short.SIZE_BYTES * 15
    }
}
