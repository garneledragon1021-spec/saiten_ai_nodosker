package jp.ebina.scorecamera

import android.content.Intent
import android.view.View
import android.widget.EditText
import android.widget.TextView
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class VoiceScoreFlowTest {
    @Test fun sampleAndCorrectionsWorkWithoutUsingMicrophone() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val context = instrumentation.targetContext
        val main = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        try {
            val monitor = instrumentation.addMonitor(VoiceScoreActivity::class.java.name, null, false)
            instrumentation.runOnMainSync { main.findViewById<View>(R.id.voiceScoreButton).performClick() }
            val voiceScreen = checkNotNull(instrumentation.waitForMonitorWithTimeout(monitor, 5_000))
            try {
                instrumentation.runOnMainSync {
                    val expression = voiceScreen.findViewById<TextView>(R.id.expression)
                    val total = voiceScreen.findViewById<TextView>(R.id.voiceTotal)
                    val input = voiceScreen.findViewById<EditText>(R.id.manualTranscript)
                    val apply = voiceScreen.findViewById<View>(R.id.applyButton)
                    fun enter(command: String) {
                        input.setText(command)
                        apply.performClick()
                    }
                    voiceScreen.findViewById<View>(R.id.sampleButton).performClick()
                    apply.performClick()
                    assertEquals("1 + 2 + 5", expression.text.toString())
                    assertEquals(View.VISIBLE, total.visibility)
                    assertEquals("合計は8点です", total.text.toString())

                    voiceScreen.findViewById<View>(R.id.undoButton).performClick()
                    assertEquals(View.GONE, total.visibility)
                    enter("4点")
                    voiceScreen.findViewById<View>(R.id.sumButton).performClick()
                    assertEquals("合計は7点です", total.text.toString())

                    voiceScreen.findViewById<View>(R.id.nextButton).performClick()
                    assertEquals(View.GONE, total.visibility)
                    assertEquals("—", expression.text.toString())

                    enter("15 + 825系")
                    assertEquals("15 + 82", expression.text.toString())
                    assertEquals("合計は97点です", total.text.toString())
                    enter("とりけし、5点、合計")
                    assertEquals("15 + 5", expression.text.toString())
                    assertEquals("合計は20点です", total.text.toString())
                    enter("やり直し")
                    assertEquals("—", expression.text.toString())
                    assertEquals(View.GONE, total.visibility)
                    enter("終了")
                    assertEquals("マイクはオフです", voiceScreen.findViewById<TextView>(R.id.microphoneStatus).text.toString())
                }
            } finally {
                instrumentation.runOnMainSync { voiceScreen.finish() }
            }
        } finally {
            instrumentation.runOnMainSync { main.finish() }
        }
    }
}
