package dev.pal.android

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.zip.ZipInputStream

@RunWith(AndroidJUnit4::class)
class BundledModelsTest {
    @Test fun builtinsAreReadyWithoutImportAndNeverEnrollASpeaker() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val before=VoiceSettings(context).read()
        ModelRepository(context).ensureBundled()
        assertTrue(ModelRepository(context).missing().isEmpty())
        assertTrue(File(context.filesDir,"models/speaker.onnx").isFile)
        assertEquals(before,VoiceSettings(context).read())
        val entries=mutableSetOf<String>()
        ZipInputStream(context.assets.open("voice/default.zip")).use { input ->
            while(true) { val entry=input.nextEntry ?: break;entries.add(entry.name);input.closeEntry() }
        }
        assertFalse(entries.contains("voiceprint.json"))
        assertEquals(setOf("encoder.onnx","decoder.onnx","joiner.onnx","tokens.txt","keywords.txt","ggml-base.bin","silero.bin","speaker.onnx","manifest.json"),entries)
    }
}
