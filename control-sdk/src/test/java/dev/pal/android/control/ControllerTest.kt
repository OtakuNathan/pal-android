package dev.pal.android.control
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class ControllerTest {
    private class Fake:Workspace {
        override val displayId=10;override val generation=1L;override val width=1080;override val height=1920
        var launches=0;var alive=true
        override fun checkAlive() { if(!alive) throw ControlFailure("WORKSPACE_LOST","gone") }
        override fun launch(packageName:String) { launches++ }
        override fun home() {}
        override fun back()=true
    }
    @Test fun rejectsUnknownStepBeforeEarlierWrite()=runBlocking {
        val w=Fake();val c=Controller { w }
        val r=c.execute("batch",JSONObject("""{"steps":[{"cmd":"launch","package":"test"},{"cmd":"shell"}]}"""))
        assertFalse(r.getBoolean("ok"));assertEquals(0,w.launches)
    }
    @Test fun lostWorkspaceNeverExecutes()=runBlocking {
        val w=Fake().apply { alive=false };val c=Controller { w }
        val r=c.execute("launch",JSONObject("""{"package":"test"}"""))
        assertEquals("WORKSPACE_LOST",r.getString("error"));assertEquals(0,w.launches)
    }
    @Test fun selectorAndPasswordSemantics() {
        val n=UiNode(text="secret",desc="secret",id="app:id/name",password=true)
        assertEquals(1,Selector("id","name").findAll(listOf(n)).size)
        assertFalse(n.toJson().toString().contains("secret"))
    }
    @Test fun partialBatchRetainsCompletedStepsWhenObservationUnavailable()=runBlocking {
        val c=Controller { Fake() }
        val r=c.execute("batch",JSONObject("""{"steps":[{"cmd":"back"},{"cmd":"recents"}]}"""))
        assertTrue(r.getBoolean("ok"))
        val steps=r.getJSONArray("results")
        assertTrue(steps.getJSONObject(0).getBoolean("ok"))
        assertFalse(steps.getJSONObject(1).getBoolean("ok"))
        assertEquals("UNSUPPORTED_ON_WORKSPACE",steps.getJSONObject(1).getString("error"))
        assertTrue(r.isNull("screen"));assertFalse(r.isNull("snapshot_error"))
    }
}
