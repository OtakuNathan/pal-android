// SPDX-License-Identifier: MIT
package dev.pal.android

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.view.Choreographer
import android.view.View

/** Native 2D renderer for desktop_avatar's current SVG robot. */
class PalAvatarView(context:Context):View(context),Choreographer.FrameCallback {
    private val artwork=SvgAvatarArtwork(context)
    private var requested=true
    private var running=false
    private var lastFrame=0L
    private var elapsed=0f
    private var clock=0f
    private var activity=PalActivity()
    init { importantForAccessibility=IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS;isClickable=false }
    fun activity(value:PalActivity) {
        if(value.mode!=activity.mode) elapsed=0f
        activity=value;contentDescription=value.caption;invalidate()
    }
    private fun schedule() {
        if(requested && isAttachedToWindow && isShown && windowVisibility==VISIBLE && ValueAnimator.areAnimatorsEnabled() && !running) {
            running=true;lastFrame=0L;Choreographer.getInstance().postFrameCallback(this)
        }
    }
    fun resume() { requested=true;schedule();invalidate() }
    private fun stopFrames() { running=false;lastFrame=0L;Choreographer.getInstance().removeFrameCallback(this) }
    fun pause() { requested=false;stopFrames() }
    override fun onAttachedToWindow() { super.onAttachedToWindow();schedule() }
    override fun onDetachedFromWindow() { stopFrames();super.onDetachedFromWindow() }
    override fun onWindowVisibilityChanged(visibility:Int) { super.onWindowVisibilityChanged(visibility);if(visibility==VISIBLE) schedule() else stopFrames() }
    override fun doFrame(time:Long) {
        if(!running) return
        if(!requested || !isShown || !ValueAnimator.areAnimatorsEnabled()) { stopFrames();invalidate();return }
        val delta=if(lastFrame==0L) 0f else ((time-lastFrame)/1_000_000_000f).coerceIn(0f,.1f)
        lastFrame=time;elapsed+=delta;clock+=delta;invalidate()
        Choreographer.getInstance().postFrameCallbackDelayed(this,33)
    }
    override fun onDraw(canvas:Canvas) {
        super.onDraw(canvas)
        val scale=minOf(width/320f,height/500f)
        if(scale<=0f) return
        val save=canvas.save()
        canvas.translate((width-320*scale)/2,(height-500*scale)/2);canvas.scale(scale,scale)
        val alpha=canvas.saveLayerAlpha(0f,0f,320f,500f,184)
        artwork.draw(canvas,activity.mode,elapsed,clock,!ValueAnimator.areAnimatorsEnabled())
        canvas.restoreToCount(alpha);canvas.restoreToCount(save)
    }
}
