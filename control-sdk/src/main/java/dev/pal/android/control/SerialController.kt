// SPDX-License-Identifier: MIT
package dev.pal.android.control

import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Sole writer: admission, effects, settling and observation occupy one critical section. */
class Controller(private val workspace:()->Workspace,private val ui:UiPort=AndroidUiPort(),private val now:()->Long=android.os.SystemClock::elapsedRealtime) {
    private val gate=Mutex()
    suspend fun <T> exclusive(block:()->T):T=gate.withLock { block() }
    suspend fun observe(allWindows:Boolean=false):Frame=gate.withLock { val w=lease();ui.observe(w,allWindows).also { w.checkAlive() } }
    suspend fun focus():EditorFocus=gate.withLock { ui.focus(lease()) }
    suspend fun query(target:Selector):List<Element> = gate.withLock { val w=lease();matching(ui.observe(w),target).also { w.checkAlive() } }
    suspend fun execute(batch:Batch):BatchReceipt=gate.withLock {
        val w=try {
            lease().also { current ->
                for(action in batch.actions) if(action is Action.Tap) require(action.x<current.viewport.width && action.y<current.viewport.height) { "Point is outside workspace" }
            }
        } catch(e:Exception) { throw AdmissionFailure(e.asFault()) }
        val receipts=ArrayList<StepReceipt>(batch.actions.size)
        for(action in batch.actions) {
            var issued=false
            val result=try {
                w.checkAlive()
                if(action is Action.Paste) ui.paste(w,action) else if(action is Action.WriteFocused) ui.writeFocused(w,action) else {
                    when(action) {
                        is Action.WriteFocused,is Action.Paste->error("Editor and clipboard writes have separate dispatch receipts")
                        is Action.Launch -> { issued=true;w.launch(action.packageName);await(w,3000) {
                            when(val app=w.foregroundApp()) {
                                ForegroundApp.Unavailable->ui.observe(w).packageName==action.packageName
                                ForegroundApp.Empty->false
                                is ForegroundApp.Present->app.packageName==action.packageName
                            }
                        } }
                        is Action.Activate -> { val item=resolve(w,action.target);issued=true;checkApplied(ui.activate(w,item)) }
                        is Action.Write -> {
                            val item=resolve(w,action.target)
                            if(!item.editable) throw ControlFailure(FaultCode.INPUT_UNSUPPORTED,"Target is not editable")
                            if(item.password && action.mode==TextMode.APPEND) throw ControlFailure(FaultCode.INPUT_UNSUPPORTED,"Unreadable password cannot be appended")
                            val wanted=(if(action.mode==TextMode.APPEND) item.text else "")+action.text
                            issued=true;checkApplied(ui.write(w,item,wanted))
                            if(!item.password) await(w,1000) { resolve(w,action.target).text==wanted }
                        }
                        is Action.Tap -> {
                            require(action.x<w.viewport.width && action.y<w.viewport.height) { "Point is outside workspace" }
                            issued=true;checkApplied(w.gesture(action.x,action.y,action.x,action.y,50))
                        }
                        is Action.Swipe -> {
                            val x=w.viewport.width;val y=w.viewport.height
                            val points=when(action.direction) {
                                Direction.UP->intArrayOf(x/2,y*4/5,x/2,y/5)
                                Direction.DOWN->intArrayOf(x/2,y/5,x/2,y*4/5)
                                Direction.LEFT->intArrayOf(x*4/5,y/2,x/5,y/2)
                                Direction.RIGHT->intArrayOf(x/5,y/2,x*4/5,y/2)
                            }
                            issued=true;checkApplied(w.gesture(points[0],points[1],points[2],points[3],action.durationMs))
                        }
                        is Action.Settle -> settle(w,action)
                        Action.Back -> { issued=true;checkApplied(w.back()) }
                        Action.Home -> { issued=true;w.home() }
                    }
                    w.checkAlive();StepReceipt.Applied
                }
            } catch(e:Exception) { if(issued) StepReceipt.Indeterminate(e.asFault()) else StepReceipt.Rejected(e.asFault()) }
            receipts+=result
            if(result !is StepReceipt.Applied) break
        }
        val observation=try {
            if(batch.actions.last() !is Action.Settle) try { settle(w,Action.Settle()) } catch(_:ControlFailure) { }
            Observation.Present(ui.observe(w).also { w.checkAlive() })
        } catch(e:Exception) { Observation.Unavailable(e.asFault()) }
        BatchReceipt(receipts,observation)
    }
    private fun lease()=workspace().also { it.checkAlive() }
    private fun checkApplied(applied:Boolean) { if(!applied) throw ControlFailure(FaultCode.ACTION_REJECTED,"Android rejected the action; observe before retrying") }
    private fun matching(frame:Frame,selector:Selector)=frame.elements.filter { item->
        val value=item.value(selector.property)
        when(val match=selector.match) { is TextMatch.Exact->value==match.text;is TextMatch.Contains->value.contains(match.text);is TextMatch.Pattern->match.regex.containsMatchIn(value) }
    }
    private suspend fun resolve(w:Workspace,target:Target):Element {
        val until=now()+target.waitMs
        do {
            w.checkAlive()
            val found=matching(ui.observe(w),target.selector)
            if(target.ordinal==null && found.size>1) throw ControlFailure(FaultCode.AMBIGUOUS_TARGET,"${found.size} controls match; select an explicit ordinal")
            found.getOrNull(target.ordinal ?: 0)?.let { return it }
            if(now()>=until) break
            delay(50)
        } while(true)
        throw ControlFailure(FaultCode.NOT_FOUND,"Control not found")
    }
    private suspend fun await(w:Workspace,timeout:Long,predicate:suspend ()->Boolean) {
        val until=now()+timeout
        do { w.checkAlive();if(predicate()) return;delay(50) } while(now()<until)
        throw ControlFailure(FaultCode.TIMEOUT,"Android did not confirm the expected state")
    }
    private suspend fun settle(w:Workspace,action:Action.Settle) {
        val started=now()
        await(w,action.deadlineMs) { now()-maxOf(started,ui.changedAt(w))>=action.quietMs }
    }
}
