package jp.ebina.scorecamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceUtteranceBufferTest {
    private val silence = ShortArray(VoiceUtteranceBuffer.FRAME_SAMPLES)
    private val voice = ShortArray(VoiceUtteranceBuffer.FRAME_SAMPLES) { 1_000 }

    @Test fun silenceAndShortClicksDoNotProduceUtterances() {
        val buffer = VoiceUtteranceBuffer()
        repeat(9_000) { index ->
            assertNull(buffer.append(if (index % 75 == 0) voice else silence))
        }
    }

    @Test fun utteranceKeepsTheFirstVoiceFrameAndFinishesAfterAPause() {
        val buffer = VoiceUtteranceBuffer()
        repeat(30) { assertNull(buffer.append(silence)) }
        repeat(20) { assertNull(buffer.append(voice)) }
        repeat(15) { assertNull(buffer.append(silence)) }
        repeat(10) { assertNull(buffer.append(voice)) }
        repeat(29) { assertNull(buffer.append(silence)) }
        val pcm = checkNotNull(buffer.append(silence))
        val firstVoiceOffset = 8 * VoiceUtteranceBuffer.FRAME_SAMPLES * Short.SIZE_BYTES
        assertEquals(0, pcm[firstVoiceOffset - 1].toInt())
        assertEquals(0xe8, pcm[firstVoiceOffset].toInt() and 0xff)
        assertEquals(0x03, pcm[firstVoiceOffset + 1].toInt())
    }

    @Test fun continuousNoiseCannotGrowTheBufferIndefinitely() {
        val buffer = VoiceUtteranceBuffer()
        repeat(30) { assertNull(buffer.append(silence)) }
        repeat(741) { assertNull(buffer.append(voice)) }
        assertNotNull(buffer.append(voice))
    }

    @Test fun steadyBackgroundNoiseDoesNotStartRecognition() {
        val buffer = VoiceUtteranceBuffer()
        repeat(200) { assertNull(buffer.append(voice)) }
        val louderVoice = ShortArray(VoiceUtteranceBuffer.FRAME_SAMPLES) { 5_000 }
        repeat(20) { assertNull(buffer.append(louderVoice)) }
        repeat(29) { assertNull(buffer.append(voice)) }
        assertNotNull(buffer.append(voice))
    }
}
