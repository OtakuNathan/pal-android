// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.Context
import android.view.Choreographer
import android.view.TextureView
import android.view.View
import android.widget.FrameLayout
import com.google.android.filament.Renderer
import com.google.android.filament.View as FilamentView
import com.google.android.filament.utils.ModelViewer
import com.google.android.filament.utils.Utils
import com.google.android.filament.android.UiHelper
import java.nio.ByteBuffer

/** Native renderer for the exact project-local GLB used by desktop_avatar. */
class PalAvatarView(context:Context):FrameLayout(context),Choreographer.FrameCallback {
    companion object { init { Utils.init() } }
    private val surface=TextureView(context).apply { isOpaque=false;alpha=.72f;isClickable=false }
    private var viewer:ModelViewer?=null
    private var running=false
    private var lastFrame=0L
    private var changedAt=0L
    private var activity=PalActivity()
    init { addView(surface,LayoutParams(-1,-1));importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS }
    fun activity(value:PalActivity) {
        if(value.mode!=activity.mode) changedAt=0
        activity=value
        contentDescription=value.caption
    }
    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        val helper=UiHelper(UiHelper.ContextErrorPolicy.DONT_CHECK).apply { isOpaque=false }
        val model=ModelViewer(surface,uiHelper=helper)
        model.view.blendMode=FilamentView.BlendMode.TRANSLUCENT
        model.renderer.clearOptions=Renderer.ClearOptions().apply { clear=true;clearColor=floatArrayOf(0f,0f,0f,0f) }
        model.engine.lightManager.setDirection(model.engine.lightManager.getInstance(model.light),-.3f,-1f,-1f)
        val bytes=context.assets.open("avatar/pal.glb").use { it.readBytes() }
        model.loadModelGlb(ByteBuffer.allocateDirect(bytes.size).apply { put(bytes);rewind() })
        model.transformToUnitCube()
        model.cameraFocalLength=42f
        viewer=model
        resume()
    }
    fun resume() { if(!running && viewer!=null) { running=true;Choreographer.getInstance().postFrameCallback(this) } }
    fun pause() { running=false;Choreographer.getInstance().removeFrameCallback(this) }
    override fun onWindowVisibilityChanged(visibility:Int) { super.onWindowVisibilityChanged(visibility);if(visibility==View.VISIBLE) resume() else pause() }
    override fun onDetachedFromWindow() { pause();viewer=null;super.onDetachedFromWindow() }
    override fun doFrame(time:Long) {
        if(!running) return
        Choreographer.getInstance().postFrameCallback(this)
        if(time-lastFrame<33_000_000L) return
        lastFrame=time
        if(changedAt==0L) changedAt=time
        val model=viewer ?: return
        val animator=model.animator
        if(animator!=null) {
            val clip=when(activity.mode) { PalMode.THINKING->"thinking";PalMode.WORKING->"working";PalMode.SLEEPING->"sleepy";PalMode.ERROR->"error";else->"Robot_Idle_Pal" }
            val index=(0 until animator.animationCount).firstOrNull { animator.getAnimationName(it)==clip }
            if(index!=null) {
                val duration=animator.getAnimationDuration(index)
                val elapsed=(time-changedAt)/1_000_000_000f
                val sample=if(activity.mode in setOf(PalMode.THINKING,PalMode.SLEEPING)) elapsed.coerceAtMost((duration-.001f).coerceAtLeast(0f)) else if(duration>0) elapsed%duration else 0f
                animator.applyAnimation(index,sample)
                animator.updateBoneMatrices()
            }
        }
        model.render(time)
    }
}
