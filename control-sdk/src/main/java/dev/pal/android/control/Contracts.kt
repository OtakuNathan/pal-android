// SPDX-License-Identifier: MIT
package dev.pal.android.control

/** Platform and transport implementations share these closed contracts, not JSON. */
@JvmInline value class DisplayId private constructor(val value:Int) {
    companion object { fun background(value:Int):DisplayId { require(value>0);return DisplayId(value) } }
}
@JvmInline value class Epoch(val value:Long)
data class Viewport(val width:Int,val height:Int) { init { require(width>0 && height>0) } }
data class Rect(val left:Int,val top:Int,val right:Int,val bottom:Int) {
    val centerX get()=(left+right)/2
    val centerY get()=(top+bottom)/2
}
enum class Property { TEXT, DESCRIPTION, RESOURCE_ID, CLASS }
sealed interface TextMatch {
    data class Exact(val text:String):TextMatch
    data class Contains(val text:String):TextMatch
    data class Pattern(val regex:Regex):TextMatch
}
data class Selector(val property:Property,val match:TextMatch)
data class Target(val selector:Selector,val ordinal:Int?=null,val waitMs:Long=5000) { init { require((ordinal==null || ordinal>=0) && waitMs in 0..10000) } }
enum class Direction { UP, DOWN, LEFT, RIGHT }
enum class TextMode { REPLACE, APPEND }
sealed interface Action {
    data class Launch(val packageName:String):Action { init { require(packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+"))) } }
    data class Activate(val target:Target):Action
    data class Write(val target:Target,val text:String,val mode:TextMode):Action
    data class WriteFocused(val editor:String,val packageName:String,val text:String):Action {
        init { require(editor.isNotBlank() && editor.length<=64 && packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) && text.length in 1..16384) }
    }
    data class Paste(val packageName:String,val text:String):Action {
        init { require(packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")) && text.length in 1..16384) }
    }
    data class Tap(val x:Int,val y:Int):Action { init { require(x>=0 && y>=0) } }
    data class Swipe(val direction:Direction,val durationMs:Long=300):Action { init { require(durationMs in 100..2000) } }
    data class Settle(val quietMs:Long=250,val deadlineMs:Long=2000):Action { init { require(quietMs in 100..2000 && deadlineMs in quietMs..10000) } }
    data object Back:Action
    data object Home:Action
}
class Batch private constructor(val actions:List<Action>) {
    companion object { fun of(actions:List<Action>):Batch { require(actions.size in 1..8);return Batch(actions.toList()) } }
}
data class Element(
    val index:Int,val parent:Int?,val text:String,val description:String,val resourceId:String,val className:String,
    val bounds:Rect,val clickable:Boolean=false,val editable:Boolean=false,val password:Boolean=false,
    val scrollable:Boolean=false,val enabled:Boolean=true,val visible:Boolean=true,val checked:Boolean=false,
) {
    fun value(property:Property)=when(property) { Property.TEXT->text;Property.DESCRIPTION->description;Property.RESOURCE_ID->resourceId;Property.CLASS->className }
}
data class Frame(val packageName:String,val activity:String,val viewport:Viewport,val epoch:Epoch,val elements:List<Element>,val truncated:Boolean=false)
enum class FaultCode { BAD_ARGS, NO_HELPER, NO_ACCESSIBILITY, WORKSPACE_LOST, HUMAN_TAKEOVER, NOT_FOUND, AMBIGUOUS_TARGET, ACTION_REJECTED, INPUT_UNSUPPORTED, INPUT_UNVERIFIED, FOCUS_MISSING, FOCUS_CHANGED, FOCUS_SCOPE, APP_ON_MAIN_SCREEN, LAUNCH_UNVERIFIED, TIMEOUT, UNKNOWN_CMD, EXECUTION_FAILED }
class ControlFailure(val code:FaultCode,message:String):RuntimeException(message)
class AdmissionFailure(val fault:Fault):RuntimeException(fault.message)
data class Fault(val code:FaultCode,val message:String)
sealed interface StepReceipt {
    data object Applied:StepReceipt
    data class Rejected(val fault:Fault):StepReceipt
    data class Indeterminate(val fault:Fault):StepReceipt
}
sealed interface Observation {
    data class Present(val frame:Frame):Observation
    data class Unavailable(val fault:Fault):Observation
}
data class BatchReceipt(val steps:List<StepReceipt>,val observation:Observation)

sealed interface ForegroundApp {
    data object Unavailable:ForegroundApp
    data object Empty:ForegroundApp
    data class Present(val packageName:String):ForegroundApp
}

enum class InputOwnership { UNAVAILABLE, OWNED, MISSING, AMBIGUOUS }
sealed interface EditorFocus {
    data class Ready(val editor:String,val packageName:String,val fieldId:Int):EditorFocus
    data class Unavailable(val fault:Fault):EditorFocus
}

/** A lease is captured once at admission and checked around every external operation. */
interface Workspace {
    val displayId:DisplayId
    val epoch:Epoch
    val viewport:Viewport
    fun checkAlive()
    fun foregroundApp():ForegroundApp=ForegroundApp.Unavailable
    fun inputOwnership(packageName:String):InputOwnership=InputOwnership.UNAVAILABLE
    fun paste(packageName:String,text:String):Unit=throw ControlFailure(FaultCode.INPUT_UNSUPPORTED,"Clipboard paste is unavailable")
    fun launch(packageName:String)
    fun home()
    fun back():Boolean
    fun gesture(x1:Int,y1:Int,x2:Int,y2:Int,durationMs:Long):Boolean
}
interface UiPort {
    fun paste(workspace:Workspace,action:Action.Paste):StepReceipt=StepReceipt.Rejected(Fault(FaultCode.INPUT_UNSUPPORTED,"Clipboard paste is unavailable"))
    fun focus(workspace:Workspace):EditorFocus=EditorFocus.Unavailable(Fault(FaultCode.INPUT_UNSUPPORTED,"Editor connections require Android 13+"))
    suspend fun writeFocused(workspace:Workspace,action:Action.WriteFocused):StepReceipt=StepReceipt.Rejected(Fault(FaultCode.INPUT_UNSUPPORTED,"Editor connections are unavailable"))
    fun observe(workspace:Workspace,allWindows:Boolean=false):Frame
    fun activate(workspace:Workspace,element:Element):Boolean
    fun write(workspace:Workspace,element:Element,text:String):Boolean
    fun changedAt(workspace:Workspace):Long
}
fun Throwable.asFault():Fault = when(this) {
    is ControlFailure->Fault(code,message.orEmpty())
    is IllegalArgumentException->Fault(FaultCode.BAD_ARGS,message.orEmpty())
    else->Fault(FaultCode.EXECUTION_FAILED,message ?: javaClass.simpleName)
}
