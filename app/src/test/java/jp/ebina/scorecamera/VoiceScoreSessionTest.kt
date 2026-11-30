package jp.ebina.scorecamera

import jp.ebina.scorecamera.VoiceScoreSession.Result
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class VoiceScoreSessionTest {
    @Test fun wholeUtteranceStartsAddsAndTotals() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("開始、いちたすにたすご、ごうけい"))
        assertEquals("1 + 2 + 5", session.expression)
        assertEquals(8L, session.total)
    }

    @Test fun separatedScoresAndHaiWorkInOneUtterance() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("開始、いち、に、ご、はい"))
        assertEquals("1 + 2 + 5", session.expression)
        assertEquals(8L, session.total)
        assertEquals(Result.TOTAL, session.submit("次、12 点 34, 5足す６ ハイ"))
        assertEquals("12 + 34 + 5 + 6", session.expression)
        assertEquals(57L, session.total)
    }

    @Test fun haiCanFollowSeparateScoresAndRequiresAtLeastOneScore() {
        val session = VoiceScoreSession()
        assertEquals(Result.STARTED, session.submit("開始"))
        assertEquals(Result.NEED_SCORE, session.submit("はい"))
        assertEquals(Result.ADDED, session.submit("125"))
        assertEquals(Result.ADDED, session.submit("5点"))
        assertEquals(Result.TOTAL, session.submit("はい。"))
        assertEquals("125 + 5", session.expression)
        assertEquals(130L, session.total)
    }

    @Test fun recognitionVariantFiveKeiCountsAsTotalWithoutChangingScores() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("開始、1足す2足す5、５ 系。"))
        assertEquals("1 + 2 + 5", session.expression)
        assertEquals(8L, session.total)
        assertEquals(Result.INVALID, session.submit("15系列"))
        assertEquals(8L, session.total)
        assertEquals(Result.ADDED, session.submit("5点"))
        assertNull(session.total)
        assertEquals(Result.TOTAL, session.submit("5系"))
        assertEquals(13L, session.total)
    }

    @Test fun recognitionVariantFiveKeiCanBeAttachedToTheLastScore() {
        val session = VoiceScoreSession()
        assertEquals(Result.STARTED, session.submit("開始"))
        assertEquals(Result.TOTAL, session.submit("15 + 825系"))
        assertEquals("15 + 82", session.expression)
        assertEquals(97L, session.total)
    }

    @Test fun unfinishedPhraseCanContinueAfterAPause() {
        val session = VoiceScoreSession()
        assertEquals(Result.STARTED, session.submit("開始"))
        assertEquals(Result.ADDED, session.submit("1足す２足す"))
        assertEquals("1 + 2 + …", session.expression)
        assertEquals(Result.NEED_OPERAND, session.submit("合計"))
        assertNull(session.total)
        assertEquals(Result.TOTAL, session.submit("5点、合計。"))
        assertEquals(8L, session.total)
        assertEquals(Result.TOTAL, session.submit("合計"))
        assertEquals(8L, session.total)
    }

    @Test fun plusCanFollowAPauseBetweenTheNumberAndOperator() {
        val session = VoiceScoreSession()
        assertEquals(Result.ADDED, session.submit("開始、いち"))
        assertEquals(Result.TOTAL, session.submit("たすにたすご、ごうけい"))
        assertEquals("1 + 2 + 5", session.expression)
        assertEquals(8L, session.total)
    }

    @Test fun unparseableUtterancesLeaveExistingScoresIntact() {
        val session = VoiceScoreSession()
        assertEquals(Result.NEED_START, session.submit("1足す2 合計"))
        assertEquals(Result.TOTAL, session.submit("開始、4 合計"))
        assertEquals(Result.INVALID, session.submit("開始、9足すえー足す5合計"))
        assertEquals(Result.INVALID, session.submit("1.2 合計"))
        assertEquals(Result.INVALID, session.submit("1,000 合計"))
        assertEquals("4", session.expression)
        assertEquals(4L, session.total)
    }

    @Test fun acceptsKanjiKanaAndFullWidthDigits() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("カイシ 三十二＋０＋ろっぴゃくごじゅうに ゴウケイ"))
        assertEquals("32 + 0 + 652", session.expression)
        assertEquals(684L, session.total)
    }

    @Test fun undoAndNextPaperCanBeSpoken() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("開始 1足す2足す5 合計"))
        assertEquals(Result.UNDONE, session.submit("取り消し"))
        assertNull(session.total)
        assertEquals(Result.TOTAL, session.submit("4点 合計"))
        assertEquals(7L, session.total)
        assertEquals(Result.NEXT, session.submit("次の答案"))
        assertEquals("", session.expression)
        assertNull(session.total)
        assertEquals(Result.NEED_SCORE, session.submit("合計"))
        assertEquals(Result.TOTAL, session.submit("零点 合計"))
        assertEquals(0L, session.total)
    }

    @Test fun shortCommandsCanBeCombinedWithPointsAndTotal() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("開始、1足す2足す5、合計"))
        assertEquals(Result.TOTAL, session.submit("とりけし4点ごうけい"))
        assertEquals("1 + 2 + 4", session.expression)
        assertEquals(7L, session.total)

        assertEquals(Result.TOTAL, session.submit("次、3足す4、合計"))
        assertEquals("3 + 4", session.expression)
        assertEquals(7L, session.total)
        assertEquals(Result.NEXT, session.submit("ツギ"))
        assertEquals("", session.expression)
        assertNull(session.total)
    }

    @Test fun restartAndStopPreserveExpectedAnswerState() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("次、9、合計"))
        assertEquals(Result.RESET, session.submit("やりなおし"))
        assertEquals("", session.expression)
        assertEquals(Result.TOTAL, session.submit("0足す2、合計"))
        assertEquals(Result.FINISHED, session.submit("しゅうりょう"))
        assertEquals("0 + 2", session.expression)
        assertEquals(2L, session.total)
    }

    @Test fun anInvalidPhraseDoesNotDiscardOrUndoScores() {
        val session = VoiceScoreSession()
        assertEquals(Result.TOTAL, session.submit("開始、1足す2、合計"))
        for (invalid in listOf("次の問題はどこ", "次、4足すx、合計", "とりけし、x、合計", "やり直し、x、合計")) {
            assertEquals(invalid, Result.INVALID, session.submit(invalid))
            assertEquals("1 + 2", session.expression)
            assertEquals(3L, session.total)
        }
    }
}
