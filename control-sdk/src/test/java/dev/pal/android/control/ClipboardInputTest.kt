package dev.pal.android.control

import org.junit.Assert.*
import org.junit.Test

class ClipboardInputTest {
    private class W:Workspace {
        override val displayId=DisplayId.background(2)
        override val epoch=Epoch(1)
        override val viewport=Viewport(1080,1920)
        var alive=true;var writes=0;var fail=false;var loseAfter=false
        override fun checkAlive() { if(!alive) throw ControlFailure(FaultCode.WORKSPACE_LOST,"lost") }
        override fun paste(packageName:String,text:String) { writes++;if(loseAfter) alive=false;if(fail) error("dispatch unknown") }
        override fun launch(packageName:String) {}
        override fun home() {}
        override fun back()=true
        override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,durationMs:Long)=true
    }
    private val action=Action.Paste("com.example","你好😀")
    @Test fun scopeAndLeaseFailuresRejectWithoutCallingTheHelper() {
        val w=W();val denied=ClipboardInput { _,_->throw ControlFailure(FaultCode.FOCUS_SCOPE,"wrong app") }
        assertTrue(denied.write(w,action) is StepReceipt.Rejected);assertEquals(0,w.writes)
        w.alive=false
        assertTrue(ClipboardInput { _,_->fail("must check lease first") }.write(w,action) is StepReceipt.Rejected)
        assertEquals(0,w.writes)
    }
    @Test fun acceptedKeyDispatchIsStillUnverifiedAndNeverRepeated() {
        val w=W();val result=ClipboardInput { _,_-> }.write(w,action)
        assertEquals(FaultCode.INPUT_UNVERIFIED,(result as StepReceipt.Indeterminate).fault.code)
        assertEquals(1,w.writes)
    }
    @Test fun helperFailureOrLeaseLossAfterDispatchRemainsUncertain() {
        for(w in listOf(W().apply { fail=true },W().apply { loseAfter=true })) {
            assertTrue(ClipboardInput { _,_-> }.write(w,action) is StepReceipt.Indeterminate)
            assertEquals(1,w.writes)
        }
    }
}
