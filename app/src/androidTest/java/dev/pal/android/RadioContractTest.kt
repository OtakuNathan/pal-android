package dev.pal.android

import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import android.media.MediaMetadataRetriever
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RadioContractTest {
    @Test(timeout=60000) fun productionDetectorHearsWakeAndExplicitOverInTheSameSentence() {
        val instrument=InstrumentationRegistry.getInstrumentation();val context=instrument.targetContext
        ModelRepository(context).ensureBundled()
        val bytes=instrument.context.assets.open("radio-fixture.wav").use { it.readBytes() }
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);var offset=12;var samples=FloatArray(0)
        while(offset+8<=bytes.size) {
            val name=String(bytes,offset,4,Charsets.US_ASCII);val length=b.getInt(offset+4)
            require(length>=0 && offset+8+length<=bytes.size)
            if(name=="data") { samples=FloatArray(length/2+16000) { if(it<length/2) b.getShort(offset+8+it*2)/32768f else 0f };break }
            offset+=8+length+(length%2)
        }
        assertTrue(samples.isNotEmpty())
        RadioDetector(File(context.filesDir,"models")).use { detector->
            val signals=ArrayList<RadioSignal>()
            for(start in samples.indices step 480) signals.addAll(detector.accept(samples.copyOfRange(start,minOf(start+480,samples.size))))
            assertTrue(signals.toString(),signals.contains(RadioSignal.WAKE))
            assertEquals(RadioSignal.WAKE,signals.first());assertEquals(RadioSignal.OVER,signals.last())
        }
    }
    @Test fun copyAndOverArePlayableLocalRecordings() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        for(name in listOf("ack-1.mp3","ack-2.mp3","ack-3.mp3","over.mp3")) {
            val metadata=MediaMetadataRetriever()
            try { context.assets.openFd("radio/$name").use { metadata.setDataSource(it.fileDescriptor,it.startOffset,it.length) }
                assertTrue(name,metadata.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()>300)
            } finally { metadata.release() }
        }
    }
}
