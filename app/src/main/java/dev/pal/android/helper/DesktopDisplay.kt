// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Display lifetime is independent of preview subscriptions. All image ownership stays on worker. */
class DesktopDisplay(private val owner:IPalShell,val width:Int,val height:Int,dpi:Int):AutoCloseable {
    private val worker=HandlerThread("pal-preview").apply { start() }
    private val queue=Handler(worker.looper)
    private val reader=ImageReader.newInstance(width,height,PixelFormat.RGBA_8888,3)
    private val projection=MutableStateFlow<Bitmap?>(null)
    val frames=projection.asStateFlow()
    val displayId:Int
    @Volatile private var closed=false
    private var enabled=false
    private var image:Image?=null
    private var scratch:Bitmap?=null
    private var scheduled=false
    private var publishedAt=0L
    private val paint=Paint(Paint.FILTER_BITMAP_FLAG)
    private val publish=Runnable {
        scheduled=false
        val latest=image
        if(latest!=null) {
            if(enabled && !closed) {
                val stride=latest.planes[0].rowStride/latest.planes[0].pixelStride
                var buffer=scratch
                if(buffer==null || buffer.width!=stride) { buffer?.recycle();buffer=Bitmap.createBitmap(stride,height,Bitmap.Config.ARGB_8888);scratch=buffer }
                buffer!!.copyPixelsFromBuffer(latest.planes[0].buffer.rewind())
                val w=minOf(width,360);val h=maxOf(1,height*w/width)
                val preview=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
                Canvas(preview).drawBitmap(buffer,Rect(0,0,width,height),Rect(0,0,w,h),paint)
                projection.value=preview;publishedAt=SystemClock.uptimeMillis()
            }
        }
    }
    init {
        reader.setOnImageAvailableListener({
            val next=runCatching { reader.acquireLatestImage() }.getOrNull()
            if(next!=null) {
                image?.close();image=next
                if(enabled && !closed && !scheduled) {
                    scheduled=true;queue.postDelayed(publish,maxOf(0,publishedAt+333-SystemClock.uptimeMillis()))
                }
            }
        },queue)
        try { displayId=owner.createDisplay(reader.surface,width,height,dpi);check(displayId>0) }
        catch(e:Exception) { closeLocal();throw e }
    }
    fun preview(enabled:Boolean) {
        if(closed) return
        queue.post {
            if(this.enabled==enabled) return@post
            this.enabled=enabled
            if(enabled && image!=null && !scheduled) { scheduled=true;queue.post(publish) }
            if(!enabled) { queue.removeCallbacks(publish);scheduled=false;scratch?.recycle();scratch=null;projection.value=null }
        }
    }
    fun release()=close()
    override fun close() {
        if(closed) return
        closed=true;runCatching { owner.releaseDisplay() };closeLocal()
    }
    private fun closeLocal() {
        closed=true
        queue.post { queue.removeCallbacks(publish);image?.close();image=null;reader.close();scratch?.recycle();scratch=null;projection.value=null;worker.quitSafely() }
    }
}
