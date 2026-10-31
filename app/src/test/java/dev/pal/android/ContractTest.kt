package dev.pal.android

import dev.pal.android.control.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class ContractTest {
    @Test fun decoderRejectsWholeBatchBeforeEffects() {
        for(raw in listOf("""[{"kind":"back"},{"kind":"shell","text":"id"}]""","""[{"kind":"tap","x":"1","y":2}]""","""[{"kind":"back","ignored":true}]""")) {
            try { ControlWire.batch(JSONArray(raw));fail("invalid command admitted") } catch(_:IllegalArgumentException) {}
        }
    }
    @Test fun selectorDoesNotInventAnOrdinal() {
        val batch=ControlWire.batch(JSONArray("""[{"kind":"activate","target":{"selector":{"property":"text","match":{"kind":"exact","value":"确认"}}}}]"""))
        assertNull((batch.actions.single() as Action.Activate).target.ordinal)
    }
    @Test fun speakerWizardRequiresThreeConsistentSamplesAndReview() {
        val wizard=Enrollment();val a=FloatArray(16) { if(it==0) 1f else 0f };val b=FloatArray(16) { if(it==1) 1f else 0f }
        wizard.accept(a)
        try { wizard.average();fail("premature profile") } catch(_:IllegalStateException) {}
        try { wizard.accept(b);fail("different speaker accepted") } catch(_:IllegalArgumentException) {}
        assertEquals(1,(wizard.state as EnrollmentState.Collecting).samples.size)
        wizard.accept(a);wizard.accept(a)
        assertTrue(wizard.state is EnrollmentState.Review);assertArrayEquals(a,wizard.average(),.0001f)
        wizard.committed("profile");assertTrue(wizard.state is EnrollmentState.Saved)
    }
    @Test fun waveformAndEmbeddingChannelsRejectNonFiniteValues() {
        try { SpeakerMath.normalize(floatArrayOf(Float.NaN));fail("invalid embedding") } catch(_:IllegalArgumentException) {}
    }
}
