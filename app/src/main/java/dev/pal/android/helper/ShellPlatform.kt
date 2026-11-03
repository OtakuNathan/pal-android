// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.annotation.SuppressLint
import android.app.ActivityOptions
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.os.PowerManager
import android.os.SystemClock
import android.view.Display
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method

internal fun Method.call(receiver:Any?,vararg arguments:Any?):Any? = try { invoke(receiver,*arguments) } catch(e:InvocationTargetException) { throw e.targetException }

/** One platform binding per helper process. No emulated Application or private-field writes. */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class ShellPlatform(val user:Int) {
    companion object { const val PACKAGE="com.android.shell";const val UID=2000 }
    val context:Context
    val displays:DisplayManager
    val input by lazy { DisplayInput() }
    val tasks by lazy { TaskService(context,user) }
    val clipboard by lazy { ClipboardBridge(context,user) }
    private val windows by lazy { Class.forName("android.view.WindowManagerGlobal").getMethod("getWindowManagerService").call(null)!! }
    init {
        check(Process.myUid()==UID)
        val threadType=Class.forName("android.app.ActivityThread")
        val thread=threadType.getMethod("currentActivityThread").call(null) ?: threadType.getMethod("systemMain").call(null)!!
        val system=threadType.getMethod("getSystemContext").call(thread) as Context
        val info=system.packageManager.getApplicationInfo(PACKAGE,0)
        val compatibilityType=Class.forName("android.content.res.CompatibilityInfo")
        val compatibility=compatibilityType.getField("DEFAULT_COMPATIBILITY_INFO").get(null)
        val loaded=threadType.getMethod("getPackageInfoNoCheck",android.content.pm.ApplicationInfo::class.java,compatibilityType).call(thread,info,compatibility)!!
        // Use Android's normal app-context factory: package contexts inherit the
        // system container's attribution, which is wrong for a shell process.
        val contextType=Class.forName("android.app.ContextImpl")
        context=contextType.getDeclaredMethod("createAppContext",threadType,Class.forName("android.app.LoadedApk")).apply { isAccessible=true }.call(null,thread,loaded) as Context
        check(context.packageName==PACKAGE && context.opPackageName==PACKAGE && context.applicationInfo.uid==UID)
        displays=context.getSystemService(DisplayManager::class.java)
    }
    fun isolateIme(display:Int) {
        if(Build.VERSION.SDK_INT>=31) windows.javaClass.getMethod("setDisplayImePolicy",Int::class.java,Int::class.java).call(windows,display,0)
        else windows.javaClass.getMethod("setShouldShowIme",Int::class.java,Boolean::class.java).call(windows,display,true)
    }
    /** Android 16 can suspend an independent display group while the main screen is awake. */
    fun wake(display:Int):Boolean {
        require(display>0)
        if(Build.VERSION.SDK_INT<36) return false
        val current=displays.getDisplay(display) ?: error("Workspace display is gone")
        if(current.state==Display.STATE_ON) return false
        val power=context.getSystemService(PowerManager::class.java)
        PowerManager::class.java.getMethod("wakeUp",Long::class.javaPrimitiveType,Int::class.javaPrimitiveType,String::class.java,Int::class.javaPrimitiveType)
            .call(power,SystemClock.uptimeMillis(),2,"Pal:workspace",display)
        val until=SystemClock.uptimeMillis()+1000
        while(displays.getDisplay(display)?.state!=Display.STATE_ON && SystemClock.uptimeMillis()<until) SystemClock.sleep(20)
        check(displays.getDisplay(display)?.state==Display.STATE_ON) { "Android did not wake the workspace display" }
        return true
    }
}

@SuppressLint("PrivateApi", "DiscouragedPrivateApi")
internal class TaskService(private val context:Context,private val user:Int) {
    private val service=Class.forName("android.app.ActivityTaskManager").getMethod("getService").call(null)!!
    private val start=service.javaClass.methods.single { it.name=="startActivityAsUser" && it.parameterTypes.size==12 }
    private val list=service.javaClass.methods.filter { it.name=="getTasks" && it.parameterTypes.size in listOf(1,3,4) }.maxBy { it.parameterTypes.size }
    private val taskType=Class.forName("android.app.TaskInfo")
    private val displayField=taskType.getField("displayId")
    private val taskField=taskType.getField("taskId")
    private val move=service.javaClass.methods.first { it.name==if(Build.VERSION.SDK_INT>=31) "moveRootTaskToDisplay" else "moveStackToDisplay" }
    private val stackField=if(Build.VERSION.SDK_INT<31) taskType.getField("stackId") else null
    private fun tasks(display:Int):List<*> = when(list.parameterTypes.size) {
        1->list.call(service,100)
        3->list.call(service,100,false,false)
        4->list.call(service,100,false,false,display)
        else->error("Unsupported Android task API")
    } as List<*>
    fun launch(display:Int,pkg:String,component:String) {
        require(display>0)
        val intent=if(component.isEmpty()) context.packageManager.getLaunchIntentForPackage(pkg) else Intent().setComponent(ComponentName(pkg,component))
        require(intent!=null && intent.component?.packageName==pkg) { "App has no launchable activity" }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val options=ActivityOptions.makeBasic().setLaunchDisplayId(display).toBundle()
        val result=start.call(service,null,ShellPlatform.PACKAGE,null,intent,null,null,null,0,0,null,options,user) as Int
        check(result in 0..3) { "Android rejected activity launch: $result" }
    }
    fun top(display:Int):Int=tasks(display).filterNotNull().firstOrNull { displayField.getInt(it)==display }?.let { taskField.getInt(it) } ?: -1
    fun topActivity(display:Int):ComponentName?=tasks(display).filterNotNull().firstOrNull { displayField.getInt(it)==display }
        ?.let { taskType.getField("topActivity").get(it) as? ComponentName }
    fun requirePasteTarget(display:Int,packageName:String) {
        require(display>0 && packageName.matches(Regex("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+")))
        val task=tasks(display).filterNotNull().firstOrNull { displayField.getInt(it)==display } ?: error("Clipboard target task is gone")
        check(taskType.getField("userId").getInt(task)==user && (taskType.getField("topActivity").get(task) as? ComponentName)?.packageName==packageName) { "Clipboard target app/user changed" }
    }
    // Main-screen metadata is used only to reject stealing a visible user's app.
    fun isOnMainScreen(packageName:String):Boolean {
        val main=tasks(0).filterNotNull().filter { displayField.getInt(it)==0 }
        return main.any {
            (if(Build.VERSION.SDK_INT>=31) taskType.getField("isVisible").getBoolean(it) else it===main.firstOrNull()) &&
                (taskType.getField("topActivity").get(it) as? ComponentName)?.packageName==packageName
        }
    }
    // An editor's package alone cannot identify its display. Refuse even an
    // inactive same-package task elsewhere, including another Android user.
    fun editorOwnership(display:Int,packageName:String):Int {
        val inventory=tasks(-1).filterNotNull()
        if(inventory.size>=100) return IPalShell.EDITOR_AMBIGUOUS
        val matching=inventory.filter { task->
            listOf("baseActivity","topActivity").any { field->
                (taskType.getField(field).get(task) as? ComponentName)?.packageName==packageName
            }
        }
        if(matching.isEmpty()) return IPalShell.EDITOR_MISSING
        if(matching.any { displayField.getInt(it)!=display || taskType.getField("userId").getInt(it)!=user }) return IPalShell.EDITOR_AMBIGUOUS
        return IPalShell.EDITOR_OWNED
    }
    fun move(task:Int,display:Int) {
        val id=if(stackField==null) task else {
            val item=tasks(-1).filterNotNull().firstOrNull { taskField.getInt(it)==task } ?: error("Task is no longer available")
            stackField.getInt(item)
        }
        move.call(service,id,display)
    }
}
