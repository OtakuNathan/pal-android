package dev.pal.android

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import java.security.MessageDigest
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AvatarContractTest {
    @Test fun runtimeSelectedLayeredArtworkRendersTheRealStateWithoutAWindowOrGpuEngine() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val bytes=context.assets.open("avatar/pal.svg").use { it.readBytes() }
        val manifest=JSONObject(context.assets.open("avatar/manifest.json").bufferedReader().use { it.readText() })
        assertEquals("raster-svg",manifest.getString("format"))
        assertEquals("desktop_avatar/client/js/pal-raster-art.js",manifest.getString("source"))
        assertEquals(manifest.getString("sha256"),MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        val textures=manifest.getJSONObject("textures")
        assertEquals(4,textures.length())
        for(name in textures.keys()) {
            val texture=context.assets.open("avatar/$name").use { it.readBytes() }
            assertEquals(textures.getString(name),MessageDigest.getInstance("SHA-256").digest(texture).joinToString("") { "%02x".format(it) })
        }
        val art=RasterAvatarArtwork(context)
        val images=PalMode.entries.associateWith { mode->
            Bitmap.createBitmap(592,887,Bitmap.Config.ARGB_8888).also { bitmap->
                art.draw(Canvas(bitmap),mode,1f,0f)
                assertEquals("outside artwork must stay transparent",0,bitmap.getPixel(0,0))
                assertTrue("textured shell must be drawn",bitmap.getPixel(296,155).ushr(24)>200)
                assertTrue("feet must be drawn",bitmap.getPixel(206,820).ushr(24)>200)
                File(context.cacheDir,"avatar-${mode.name.lowercase()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            }
        }
        try {
            for(mode in listOf(PalMode.THINKING,PalMode.WORKING,PalMode.SLEEPING,PalMode.ERROR)) {
                assertFalse("$mode must change the rendered pose",images.getValue(PalMode.STANDBY).sameAs(images.getValue(mode)))
            }
            for(mode in PalMode.entries) assertEquals(images.getValue(PalMode.STANDBY).getPixel(206,820),images.getValue(mode).getPixel(206,820))
            val neutral=images.getValue(PalMode.STANDBY)
            assertTrue("cyan iris must overlay the textured dark screen",android.graphics.Color.blue(neutral.getPixel(236,260))>android.graphics.Color.red(neutral.getPixel(236,260)))
        } finally { images.values.forEach { it.recycle() } }
    }
}
