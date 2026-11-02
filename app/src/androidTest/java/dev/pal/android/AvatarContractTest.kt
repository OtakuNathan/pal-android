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
    @Test fun currentSvgArtworkRendersTheRealStateWithoutAWindowOrGpuEngine() {
        val context=InstrumentationRegistry.getInstrumentation().targetContext
        val bytes=context.assets.open("avatar/pal.svg").use { it.readBytes() }
        val manifest=JSONObject(context.assets.open("avatar/manifest.json").bufferedReader().use { it.readText() })
        assertEquals("svg",manifest.getString("format"))
        assertEquals("desktop_avatar/client/js/pal-svg-avatar.js",manifest.getString("source"))
        assertEquals(manifest.getString("sha256"),MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) })
        val art=SvgAvatarArtwork(context)
        val images=PalMode.entries.associateWith { mode->
            Bitmap.createBitmap(320,500,Bitmap.Config.ARGB_8888).also { bitmap->
                art.draw(Canvas(bitmap),mode,1f,0f)
                assertEquals("outside artwork must stay transparent",0,bitmap.getPixel(0,0))
                assertTrue("robot face must be drawn",bitmap.getPixel(160,220).ushr(24)>200)
                assertTrue("fixed feet must be drawn",bitmap.getPixel(122,452).ushr(24)>200)
                File(context.cacheDir,"avatar-${mode.name.lowercase()}.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG,100,it) }
            }
        }
        try {
            for(mode in listOf(PalMode.THINKING,PalMode.WORKING,PalMode.SLEEPING,PalMode.ERROR)) {
                assertFalse("$mode must change the rendered pose",images.getValue(PalMode.STANDBY).sameAs(images.getValue(mode)))
            }
            // Body breathing/head tilt never move the legs or feet.
            for(mode in PalMode.entries) assertEquals(images.getValue(PalMode.STANDBY).getPixel(122,452),images.getValue(mode).getPixel(122,452))
        } finally { images.values.forEach { it.recycle() } }
    }
}
