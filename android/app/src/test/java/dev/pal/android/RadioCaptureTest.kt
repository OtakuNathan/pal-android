package dev.pal.android

import org.junit.Assert.*
import org.junit.Test
import java.util.UUID

class RadioCaptureTest {
    @Test fun silenceAndMoreThanThirtySecondsDoNotFinishTheUtterance() {
        val capture=RadioCapture(listOf(floatArrayOf(.5f)))
        repeat(2000) { capture.append(FloatArray(480)) }
        capture.append(floatArrayOf(.25f))
        val audio=capture.finish()
        assertEquals(960002,audio.size);assertEquals(.5f,audio.first(),0f);assertEquals(.25f,audio.last(),0f)
        assertTrue(runCatching { capture.finish() }.isFailure)
    }
    @Test fun wakeLeadKeepsTheFirstCommandWordsAndDropsOldAmbientAudio() {
        val lead=RadioLead()
        repeat(100) { i->lead.append(FloatArray(480) { i.toFloat() }) }
        val capture=RadioCapture(lead.take());capture.append(floatArrayOf(100f))
        val audio=capture.finish()
        assertTrue(audio.size<=32001);assertTrue(audio.first()>0);assertEquals(100f,audio.last(),0f)
        assertTrue(lead.take().isEmpty())
    }
    @Test fun framingWordsAreRemovedOnlyAtTheEnds() {
        assertEquals("检查 over 变量",RadioProtocol.content("Hey Pal，检查 over 变量。OVER！"))
        assertEquals("查一下天气",RadioProtocol.content("嘿泡，查一下天气，over。"))
        assertEquals("这项覆盖检查",RadioProtocol.content("这项覆盖检查"))
        assertEquals("结果是 over 变量",RadioProtocol.reply("结果是 over 变量，OVER。"))
    }
    @Test fun copyRequiresALiveVoiceInputAndOnlyPlaysOncePerTurn() {
        val cues=RadioAcknowledgements();val input=InputId(UUID.randomUUID().toString())
        val frame=CompanionFrame.TurnStarted("turn-request",setOf(input))
        assertFalse(cues.accept(frame,emptySet()))
        assertTrue(cues.accept(frame,setOf(input)))
        assertFalse(cues.accept(frame,setOf(input)))
        assertFalse(RadioAcknowledgements().accept(frame,emptySet()))
    }
}
