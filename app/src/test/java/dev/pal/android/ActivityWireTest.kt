package dev.pal.android

import org.junit.Assert.*
import org.junit.Test

class ActivityWireTest {
    @Test fun activityAndCommandsDoNotBecomeChatReplies() {
        val activity=CompanionWire.decode("""{"v":1,"type":"activity","mode":"working","tool":"run_shell"}""")
        assertTrue(activity.value is CompanionFrame.Activity)
        assertNull(activity.delivery)
        assertTrue((activity.value as CompanionFrame.Activity).value.caption.contains("run_shell"))
        val commands=CompanionWire.decode("""{"v":1,"type":"commands","commands":[{"command":"android_pair","description":"配对手机"}]}""")
        assertEquals("android_pair",(commands.value as CompanionFrame.Commands).values.single().command)
        assertTrue(runCatching { CompanionWire.decode("""{"v":1,"type":"commands","commands":[{"command":"<script>","description":"bad"}]}""") }.isFailure)
    }
}
