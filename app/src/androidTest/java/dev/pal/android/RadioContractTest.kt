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
        val samples=fixture("radio-fixture.wav")
        assertTrue(samples.isNotEmpty())
        RadioDetector(File(context.filesDir,"models")).use { detector->
            val signals=ArrayList<RadioSignal>()
            for(start in samples.indices step 480) signals.addAll(detector.accept(samples.copyOfRange(start,minOf(start+480,samples.size))))
            assertTrue(signals.toString(),signals.contains(RadioSignal.WAKE))
            assertEquals(RadioSignal.WAKE,signals.first());assertEquals(RadioSignal.OVER,signals.last())
        }
    }
    @Test(timeout=60000) fun speakerEvidenceDoesNotIncludeLongSilentPauses() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        ModelRepository(context).ensureBundled()
        val words=fixture("voice-fixture.wav")
        val padded=FloatArray(words.size+16000*30);words.copyInto(padded,16000*15)
        val speech=Whisper.speech(padded,File(context.filesDir,"models/silero.bin").path)
        assertTrue("speech was lost",speech.size>16000)
        assertTrue("silence became speaker evidence",speech.size<words.size+32000)
    }
    @Test(timeout=60000) fun idleBackgroundAndTwoExchangesDoNotLoseTheSecondWake() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        ModelRepository(context).ensureBundled()
        val samples=fixture("radio-background-fixture.wav")
        RadioDetector(File(context.filesDir,"models")).use { detector->
            val signals=ArrayList<RadioSignal>()
            for(start in samples.indices step 480) {
                for(signal in detector.accept(samples.copyOfRange(start,minOf(start+480,samples.size)))) {
                    signals.add(signal)
                    if(signal==RadioSignal.OVER) detector.reset()
                }
            }
            assertEquals(listOf(RadioSignal.WAKE,RadioSignal.OVER,RadioSignal.WAKE,RadioSignal.OVER),signals)
        }
    }
    private fun fixture(name:String):FloatArray {
        val bytes=InstrumentationRegistry.getInstrumentation().context.assets.open(name).use { it.readBytes() }
        val b=ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);var offset=12
        while(offset+8<=bytes.size) {
            val chunk=String(bytes,offset,4,Charsets.US_ASCII);val length=b.getInt(offset+4)
            require(length>=0 && offset+8+length<=bytes.size)
            if(chunk=="data") return FloatArray(length/2+16000) { if(it<length/2) b.getShort(offset+8+it*2)/32768f else 0f }
            offset+=8+length+(length%2)
        }
        error("Fixture lacks PCM data")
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
