package dev.pal.android.control

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ControllerTest {
    private class WorkspaceStub:Workspace {
        override val displayId=DisplayId.background(2)
        override val epoch=Epoch(1)
        override val viewport=Viewport(640,960)
        var alive=true;var effects=0;var app:ForegroundApp=ForegroundApp.Unavailable
        override fun foregroundApp()=app
        override fun checkAlive() { if(!alive) throw ControlFailure(FaultCode.WORKSPACE_LOST,"lost") }
        override fun launch(packageName:String) { effects++ }
        override fun home() { effects++ }
        override fun back():Boolean { effects++;return true }
        override fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,durationMs:Long):Boolean { effects++;return true }
    }
    private class UiStub:UiPort {
        var elements=listOf(Element(0,null,"确认","","button","Button",Rect(0,0,20,20),clickable=true))
        var focusedReceipt:StepReceipt=StepReceipt.Rejected(Fault(FaultCode.FOCUS_CHANGED,"stale"))
        override suspend fun writeFocused(workspace:Workspace,action:Action.WriteFocused)=focusedReceipt
        override fun paste(workspace:Workspace,action:Action.Paste)=focusedReceipt
        var reads=0;var failAfter=Int.MAX_VALUE;var clicks=0
        override fun observe(workspace:Workspace,allWindows:Boolean):Frame { if(++reads>failAfter) error("snapshot unavailable");return Frame("app","Page",workspace.viewport,workspace.epoch,elements) }
        override fun activate(workspace:Workspace,element:Element):Boolean { clicks++;return true }
        override fun write(workspace:Workspace,element:Element,text:String)=false
        override fun changedAt(workspace:Workspace)=0L
    }
    private fun controller(w:WorkspaceStub,u:UiStub)=Controller({w},u) { System.nanoTime()/1000000 }
    @Test fun leaseLossRejectsBeforeAnyEffect()=runBlocking {
        val w=WorkspaceStub().apply { alive=false };val u=UiStub()
        try { controller(w,u).execute(Batch.of(listOf(Action.Back)));fail("lease must reject") } catch(e:AdmissionFailure) { assertEquals(FaultCode.WORKSPACE_LOST,e.fault.code) }
        assertEquals(0,w.effects)
    }
    @Test fun invalidLateCoordinateRejectsTheWholeBatch()=runBlocking {
        val w=WorkspaceStub();val u=UiStub()
        try { controller(w,u).execute(Batch.of(listOf(Action.Back,Action.Tap(640,10))));fail("point must reject") }
        catch(e:AdmissionFailure) { assertEquals(FaultCode.BAD_ARGS,e.fault.code) }
        assertEquals(0,w.effects)
    }
    @Test fun ambiguousTargetRequiresExplicitOrdinal()=runBlocking {
        val w=WorkspaceStub();val u=UiStub().apply { elements=elements+elements[0].copy(index=1) }
        val target=Target(Selector(Property.TEXT,TextMatch.Exact("确认")),waitMs=0)
        val result=controller(w,u).execute(Batch.of(listOf(Action.Activate(target))))
        assertEquals(FaultCode.AMBIGUOUS_TARGET,(result.steps.single() as StepReceipt.Rejected).fault.code)
        assertEquals(0,u.clicks)
        val explicit=controller(w,u).execute(Batch.of(listOf(Action.Activate(target.copy(ordinal=1)))))
        assertEquals(StepReceipt.Applied,explicit.steps.single());assertEquals(1,u.clicks)
    }
    @Test fun appliedEffectSurvivesFailedFinalObservation()=runBlocking {
        val w=WorkspaceStub();val u=UiStub().apply { failAfter=0 }
        val result=controller(w,u).execute(Batch.of(listOf(Action.Back)))
        assertEquals(1,w.effects);assertEquals(StepReceipt.Applied,result.steps.single());assertTrue(result.observation is Observation.Unavailable)
    }
    @Test fun launchAndCoordinatesWorkWithoutAccessibility()=runBlocking {
        val w=WorkspaceStub().apply { app=ForegroundApp.Present("com.example") };val u=UiStub().apply { failAfter=0 }
        val result=controller(w,u).execute(Batch.of(listOf(Action.Launch("com.example"),Action.Tap(10,20),Action.Swipe(Direction.UP))))
        assertEquals(3,w.effects);assertTrue(result.steps.all { it==StepReceipt.Applied })
        assertTrue(result.observation is Observation.Unavailable)
    }
    @Test fun focusedInputStopsTheBatchOnRejectedOrUncertainDispatch()=runBlocking {
        for(receipt in listOf(StepReceipt.Rejected(Fault(FaultCode.FOCUS_CHANGED,"stale")),StepReceipt.Indeterminate(Fault(FaultCode.INPUT_UNVERIFIED,"submitted")))) {
            val w=WorkspaceStub();val u=UiStub().apply { focusedReceipt=receipt }
            val result=controller(w,u).execute(Batch.of(listOf(Action.WriteFocused("lease","com.example","hello"),Action.Back)))
            assertEquals(listOf(receipt),result.steps);assertEquals(0,w.effects)
        }
    }
    @Test fun clipboardInputStopsBeforeLaterNavigation()=runBlocking {
        val w=WorkspaceStub();val receipt=StepReceipt.Indeterminate(Fault(FaultCode.INPUT_UNVERIFIED,"inspect pixels"))
        val u=UiStub().apply { focusedReceipt=receipt }
        val result=controller(w,u).execute(Batch.of(listOf(Action.Paste("com.example","hello"),Action.Home)))
        assertEquals(listOf(receipt),result.steps);assertEquals(0,w.effects)
    }
    @Test fun passwordAppendStopsBeforeWriteAndLaterEffects()=runBlocking {
        val w=WorkspaceStub();val u=UiStub().apply { elements=listOf(elements[0].copy(editable=true,password=true)) }
        val target=Target(Selector(Property.TEXT,TextMatch.Exact("确认")),waitMs=0)
        val result=controller(w,u).execute(Batch.of(listOf(Action.Write(target,"secret",TextMode.APPEND),Action.Back)))
        assertEquals(1,result.steps.size);assertEquals(0,w.effects);assertTrue(result.steps.single() is StepReceipt.Rejected)
    }
}
