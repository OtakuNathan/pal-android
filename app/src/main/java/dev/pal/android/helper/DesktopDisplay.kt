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
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import dev.pal.android.control.*

data class DesktopImage(val width:Int,val height:Int,val png:ByteArray,val ageMs:Long)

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
    private var receivedAt=0L
    @Volatile var frameNumber=0L;private set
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
                image?.close();image=next;receivedAt=SystemClock.uptimeMillis();frameNumber++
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
    /** One explicit full-resolution read, independent of preview subscriptions and accessibility. */
    fun snapshot(maxEdge:Int,afterFrame:Long=-1):DesktopImage {
        require(maxEdge in 256..1920)
        val result=CompletableFuture<DesktopImage>()
        val started=SystemClock.uptimeMillis()
        val until=started+3000
        val earliest=started+if(afterFrame>=0) 1000 else 0
        val settleUntil=started+1000
        val attempt=object:Runnable { override fun run() {
            if(result.isDone) return
            if(closed) { result.completeExceptionally(ControlFailure(FaultCode.WORKSPACE_LOST,"Workspace display was released"));return }
            val latest=image
            if(latest==null || frameNumber<=afterFrame) {
                if(SystemClock.uptimeMillis()>=until) result.completeExceptionally(ControlFailure(FaultCode.TIMEOUT,"Workspace has not produced an image"))
                else queue.postDelayed(this,25)
                return
            }
            // Wake can submit a fresh black composition before the activity redraws.
            // Wait for a bounded quiet interval, retaining only the latest buffer.
            // Animated pages still return within the settling deadline.
            val now=SystemClock.uptimeMillis()
            if(now<earliest || (now<settleUntil && now-receivedAt<100)) {
                queue.postDelayed(this,25);return
            }
            try {
                val plane=latest.planes[0];require(plane.pixelStride==4)
                val source=plane.buffer.duplicate();val packed=ByteBuffer.allocate(width*height*4)
                for(row in 0 until height) {
                    source.limit(plane.buffer.limit());source.position(row*plane.rowStride);source.limit(source.position()+width*4);packed.put(source)
                }
                packed.flip()
                val full=Bitmap.createBitmap(width,height,Bitmap.Config.ARGB_8888)
                var scaled:Bitmap?=null
                try {
                    full.copyPixelsFromBuffer(packed)
                    val ratio=minOf(1f,maxEdge.toFloat()/maxOf(width,height))
                    val w=maxOf(1,(width*ratio).toInt());val h=maxOf(1,(height*ratio).toInt())
                    val bitmap=if(w==width && h==height) full else Bitmap.createScaledBitmap(full,w,h,true).also { scaled=it }
                    val output=ByteArrayOutputStream();check(bitmap.compress(Bitmap.CompressFormat.PNG,100,output))
                    val png=output.toByteArray();require(png.size<=10*1024*1024) { "Screenshot too large; choose a smaller max_edge" }
                    result.complete(DesktopImage(w,h,png,(SystemClock.uptimeMillis()-receivedAt).coerceAtLeast(0)))
                } finally { scaled?.recycle();full.recycle() }
            } catch(e:Exception) { result.completeExceptionally(e) }
        } }
        check(queue.post(attempt)) { "Workspace image worker has stopped" }
        return try { result.get(4,TimeUnit.SECONDS) }
        catch(e:java.util.concurrent.ExecutionException) { throw (e.cause as? Exception ?: e) }
        catch(e:java.util.concurrent.TimeoutException) { result.cancel(false);throw ControlFailure(FaultCode.TIMEOUT,"Workspace image read timed out") }
        catch(e:InterruptedException) { result.cancel(false);Thread.currentThread().interrupt();throw e }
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
