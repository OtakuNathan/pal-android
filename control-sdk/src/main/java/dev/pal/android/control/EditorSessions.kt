// SPDX-License-Identifier: MIT
package dev.pal.android.control

import java.util.UUID
import kotlinx.coroutines.delay

internal data class EditorDescriptor(val packageName:String,val fieldId:Int,val readable:Boolean)
internal data class EditorText(val text:String,val start:Int,val end:Int,val offset:Int) {
    fun valid()=start in 0..text.length && end in 0..text.length
}
internal interface EditorConnection {
    fun read(before:Int,after:Int):EditorText?
    fun commit(text:String)
}

/** No Android handles, editor text or main-screen contents cross this boundary. */
internal class EditorSessions(private val scope:(Workspace,String)->Unit,private val now:()->Long={System.nanoTime()/1000000}) {
    private class Session(val descriptor:EditorDescriptor,val connection:EditorConnection)
    private class Binding(val token:String,val session:Session,val workspace:Workspace)
    private var session:Session?=null
    private var binding:Binding?=null

    @Synchronized fun start(descriptor:EditorDescriptor,connection:EditorConnection) {
        session=Session(descriptor,connection);binding=null
    }
    @Synchronized fun finish() { session=null;binding=null }
    fun inspect(w:Workspace):EditorFocus=try {
        val (candidate,previous)=synchronized(this) { session to binding }
        val current=candidate ?: throw ControlFailure(FaultCode.FOCUS_MISSING,"No active editor input connection")
        guard(w,current)
        val reusable=previous!=null && previous.session===current && sameScope(previous.workspace,w) && runCatching { previous.workspace.checkAlive() }.isSuccess
        synchronized(this) {
            if(session!==current) throw ControlFailure(FaultCode.FOCUS_CHANGED,"Editor changed during ownership inspection")
            val bound=if(reusable && binding===previous) requireNotNull(previous)
                else Binding(UUID.randomUUID().toString(),current,w).also { binding=it }
            EditorFocus.Ready(bound.token,current.descriptor.packageName,current.descriptor.fieldId)
        }
    } catch(e:Exception) { synchronized(this) { binding=null };EditorFocus.Unavailable(e.asFault()) }

    private fun sameScope(a:Workspace,b:Workspace)=a.displayId==b.displayId && a.epoch==b.epoch
    private fun guard(w:Workspace,s:Session) {
        w.checkAlive()
        scope(w,s.descriptor.packageName)
        if(!s.descriptor.readable) throw ControlFailure(FaultCode.INPUT_UNSUPPORTED,"Focused input requires a non-password text editor")
    }
    @Synchronized private fun live(w:Workspace,action:Action.WriteFocused):Binding {
        val bound=binding ?: throw ControlFailure(FaultCode.FOCUS_CHANGED,"Read android_focus before focused input")
        if(bound.token!=action.editor || bound.session!==session || !sameScope(bound.workspace,w) || bound.session.descriptor.packageName!=action.packageName)
            throw ControlFailure(FaultCode.FOCUS_CHANGED,"Editor session changed; observe focus again before input")
        return bound
    }
    private fun checked(w:Workspace,a:Action.WriteFocused):Binding {
        val bound=live(w,a)
        bound.workspace.checkAlive()
        // Window/task inspection can call back into the app's main thread.
        // Never retain the lifecycle monitor across those Binder operations.
        guard(w,bound.session)
        return live(w,a).also { if(it!==bound) throw ControlFailure(FaultCode.FOCUS_CHANGED,"Editor changed during ownership inspection") }
    }
    private fun read(w:Workspace,a:Action.WriteFocused,b:Binding,before:Int):EditorText? {
        if(checked(w,a)!==b) throw ControlFailure(FaultCode.FOCUS_CHANGED,"Editor changed")
        val result=b.session.connection.read(before,32)
        checked(w,a)
        return result?.takeIf { it.valid() && it.text.length<=65536 }
    }
    suspend fun write(w:Workspace,action:Action.WriteFocused):StepReceipt {
        var dispatched=false
        return try {
            val bound=checked(w,action)
            val before=read(w,action,bound,32)
            checked(w,action)
            synchronized(this) {
                live(w,action)
                dispatched=true
                bound.session.connection.commit(action.text)
            }
            if(before==null || before.offset<0) return unverified()
            val until=now()+1000
            do {
                val after=read(w,action,bound,action.text.length+32)
                if(matches(before,after,action.text)) return StepReceipt.Applied
                if(now()>=until) break
                delay(50)
            } while(true)
            unverified()
        } catch(e:Exception) {
            synchronized(this) { binding=null }
            if(dispatched) StepReceipt.Indeterminate(e.asFault()) else StepReceipt.Rejected(e.asFault())
        }
    }
    @Synchronized private fun unverified():StepReceipt {
        binding=null
        return StepReceipt.Indeterminate(Fault(FaultCode.INPUT_UNVERIFIED,"Text was submitted; matching editor readback is unavailable. Inspect a screenshot before continuing; do not repeat input."))
    }
    private fun matches(before:EditorText?,after:EditorText?,text:String):Boolean {
        if(before==null || after==null || before.offset<0 || after.offset<0 || after.start!=after.end) return false
        val start=minOf(before.start,before.end);val end=maxOf(before.start,before.end)
        if(after.offset.toLong()+after.start!=before.offset.toLong()+start+text.length) return false
        val left=before.text.substring(0,start).takeLast(32)+text
        val right=before.text.substring(end).take(32)
        return after.text.substring(0,after.start).endsWith(left) && after.text.substring(after.end).startsWith(right)
    }
}
