package dev.pal.android.control

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class EditorSessionsTest {
    private class Desktop:Workspace {
        override val displayId=DisplayId.background(4)
        override val epoch=Epoch(7)
        override val viewport=Viewport(1080,1920)
        var alive=true;var owned=true
        override fun checkAlive() { if(!alive) throw ControlFailure(FaultCode.WORKSPACE_LOST,"lost") }
        override fun launch(packageName:String) {}
        override fun home() {}
        override fun back()=true
        override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,durationMs:Long)=true
    }
    private class Editor(var value:String="old",var start:Int=3,var end:Int=3):EditorConnection {
        var writes=0;var reads=0;var ignored=false;var readable=true;var offset=0
        var onRead:(()->Unit)?=null;var onWrite:(()->Unit)?=null
        override fun read(before:Int,after:Int):EditorText? {
            reads++;onRead?.invoke();return if(readable) EditorText(value,start,end,offset) else null
        }
        override fun commit(text:String) {
            writes++
            if(!ignored) { val lo=minOf(start,end);val hi=maxOf(start,end);value=value.substring(0,lo)+text+value.substring(hi);start=lo+text.length;end=start }
            onWrite?.invoke()
        }
    }
    private val descriptor=EditorDescriptor("com.example",17,true)
    private fun engine():EditorSessions {
        var clock=0L
        return EditorSessions({w,_->if(!(w as Desktop).owned) throw ControlFailure(FaultCode.FOCUS_SCOPE,"shared package")},{clock+=2000;clock})
    }
    private fun action(f:EditorFocus.Ready,text:String="你好😀")=Action.WriteFocused(f.editor,f.packageName,text)
    @Test fun aClickWithoutAnEditorCannotCreateALease() {
        val e=engine();assertEquals(FaultCode.FOCUS_MISSING,(e.inspect(Desktop()) as EditorFocus.Unavailable).fault.code)
    }
    @Test fun anEditorRestartDuringOwnershipInspectionCannotPublishAStaleLease() {
        lateinit var e:EditorSessions
        var change=false
        e=EditorSessions({_,_->if(change) { change=false;e.start(descriptor,Editor()) }})
        e.start(descriptor,Editor());change=true
        assertEquals(FaultCode.FOCUS_CHANGED,(e.inspect(Desktop()) as EditorFocus.Unavailable).fault.code)
    }
    @Test fun repeatedFocusObservationsPreserveAnUnchangedEditorIdentity()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor();e.start(descriptor,port)
        val first=e.inspect(w) as EditorFocus.Ready;val current=e.inspect(w) as EditorFocus.Ready
        assertEquals(first.editor,current.editor)
        assertEquals(StepReceipt.Applied,e.write(w,action(first)));assertEquals(1,port.writes)
    }
    @Test fun identicalPackageAndFieldOnRestartStillInvalidateOldLease()=runBlocking {
        val e=engine();val w=Desktop();val first=Editor();val second=Editor();e.start(descriptor,first)
        val old=e.inspect(w) as EditorFocus.Ready;e.start(descriptor,second)
        assertTrue(e.write(w,action(old)) is StepReceipt.Rejected)
        val current=e.inspect(w) as EditorFocus.Ready;assertNotEquals(old.editor,current.editor)
        assertEquals(StepReceipt.Applied,e.write(w,action(current)))
        assertEquals(0,first.writes);assertEquals(1,second.writes)
    }
    @Test fun revokedDisplayOwnershipRefusesBeforeReadingOrWriting()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor();e.start(descriptor,port);val focus=e.inspect(w) as EditorFocus.Ready
        w.owned=false
        val receipt=e.write(w,action(focus)) as StepReceipt.Rejected
        assertEquals(FaultCode.FOCUS_SCOPE,receipt.fault.code);assertEquals(0,port.writes);assertEquals(0,port.reads)
    }
    @Test fun focusChangingDuringReadDoesNotRetargetTheNewEditor()=runBlocking {
        val e=engine();val w=Desktop();val old=Editor();val other=Editor();e.start(descriptor,old);val f=e.inspect(w) as EditorFocus.Ready
        old.onRead={e.start(descriptor,other)}
        assertTrue(e.write(w,action(f)) is StepReceipt.Rejected);assertEquals(0,old.writes);assertEquals(0,other.writes)
    }
    @Test fun workspaceLossWhileReadingPreventsTextDispatch()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor();e.start(descriptor,port);val f=e.inspect(w) as EditorFocus.Ready
        port.onRead={w.alive=false}
        assertEquals(FaultCode.WORKSPACE_LOST,(e.write(w,action(f)) as StepReceipt.Rejected).fault.code);assertEquals(0,port.writes)
    }
    @Test fun focusChangingAfterDispatchIsUncertainAndNeverReplayed()=runBlocking {
        val e=engine();val w=Desktop();val old=Editor();val other=Editor();e.start(descriptor,old);val f=e.inspect(w) as EditorFocus.Ready
        old.onWrite={e.start(descriptor,other)}
        assertTrue(e.write(w,action(f)) is StepReceipt.Indeterminate);assertEquals(1,old.writes);assertEquals(0,other.writes)
    }
    @Test fun insertionReplacesOnlyTheSelectionAndVerifiesUnicodeReadback()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor("aXXb",1,3);e.start(descriptor,port);val f=e.inspect(w) as EditorFocus.Ready
        assertEquals(StepReceipt.Applied,e.write(w,action(f)));assertEquals("a你好😀b",port.value);assertEquals(1,port.writes)
    }
    @Test fun anIgnoredInsertionOfRepeatedTextIsNotAMatch()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor("aaaa",4,4).apply { ignored=true };e.start(descriptor,port);val f=e.inspect(w) as EditorFocus.Ready
        assertTrue(e.write(w,action(f,"a")) is StepReceipt.Indeterminate);assertEquals(1,port.writes)
    }
    @Test fun missingReadbackDoesNotClaimThatNoTextWasWritten()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor().apply { readable=false };e.start(descriptor,port);val f=e.inspect(w) as EditorFocus.Ready
        assertEquals(FaultCode.INPUT_UNVERIFIED,(e.write(w,action(f)) as StepReceipt.Indeterminate).fault.code);assertEquals(1,port.writes)
    }
    @Test fun serviceDisconnectAndSensitiveEditorsCannotReuseALease()=runBlocking {
        val e=engine();val w=Desktop();val port=Editor();e.start(descriptor,port);val f=e.inspect(w) as EditorFocus.Ready;e.finish()
        assertTrue(e.write(w,action(f)) is StepReceipt.Rejected)
        e.start(descriptor.copy(readable=false),port)
        assertEquals(FaultCode.INPUT_UNSUPPORTED,(e.inspect(w) as EditorFocus.Unavailable).fault.code);assertEquals(0,port.writes)
    }
}
