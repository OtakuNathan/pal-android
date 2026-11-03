package dev.pal.android.helper

import android.view.KeyEvent
import org.junit.Assert.*
import org.junit.Test

class PasteTransferTest {
    private class Slot(var value:String?="old"):ClipboardSlot<String> {
        var unreadable=false;val writes=ArrayList<String?>()
        override fun read()=if(unreadable) null else value
        override fun present()=value!=null
        override fun described()=value!=null
        override fun put(value:String?) { writes+=value;this.value=value }
        override fun ours(value:String)=value=="ours"
    }
    @Test fun originalOrEmptyClipboardIsRestoredAfterOneDispatch() {
        for(previous in listOf("old",null)) {
            val slot=Slot(previous);var sent=0
            withPasteClipboard(slot,"ours") { assertEquals("ours",slot.value);sent++ }
            assertEquals(1,sent);assertEquals(previous,slot.value);assertEquals(listOf("ours",previous),slot.writes)
        }
    }
    @Test fun userCopyDuringDispatchIsPreserved() {
        val slot=Slot()
        withPasteClipboard(slot,"ours") { slot.value="user's new copy" }
        assertEquals("user's new copy",slot.value);assertEquals(listOf("ours"),slot.writes)
    }
    @Test fun failedDispatchRestoresClipboardWithoutReplay() {
        val slot=Slot();var sent=0
        try { withPasteClipboard(slot,"ours") { sent++;error("key failed") };fail("must fail") }
        catch(_:IllegalStateException) {}
        assertEquals(1,sent);assertEquals("old",slot.value)
    }
    @Test fun unreadableExistingClipboardIsNotOverwritten() {
        val slot=Slot().apply { unreadable=true }
        try { withPasteClipboard(slot,"ours") { fail("must not send") };fail("must refuse") }
        catch(_:IllegalStateException) {}
        assertEquals("old",slot.value);assertTrue(slot.writes.isEmpty())
    }
    @Test fun chordUsesOnlyCtrlAndVAndReleasesAfterFailure() {
        for(rejectV in listOf(false,true)) {
            val events=ArrayList<Triple<Int,Int,Int>>()
            try { pasteChord { action,key,meta->events+=Triple(action,key,meta);!(rejectV && action==KeyEvent.ACTION_DOWN && key==KeyEvent.KEYCODE_V) } }
            catch(_:IllegalStateException) { assertTrue(rejectV) }
            assertEquals(listOf(KeyEvent.KEYCODE_CTRL_LEFT,KeyEvent.KEYCODE_V,KeyEvent.KEYCODE_V,KeyEvent.KEYCODE_CTRL_LEFT),events.map { it.second })
            assertEquals(listOf(KeyEvent.ACTION_DOWN,KeyEvent.ACTION_DOWN,KeyEvent.ACTION_UP,KeyEvent.ACTION_UP),events.map { it.first })
            assertEquals(0,events.last().third)
        }
    }
}
