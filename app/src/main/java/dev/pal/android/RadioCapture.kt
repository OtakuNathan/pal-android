// SPDX-License-Identifier: MIT
package dev.pal.android

/** Half-duplex voice framing belongs to the phone, never to the model prompt. */
object RadioProtocol {
    const val OVER="pal-radio-over"
    // Per-stream keywords supplement the user's existing wake file.
    const val keywords="OW1 V ER0 @pal-radio-over/h ēi p à ěr @嘿帕尔/n ǐ h ǎo p à ěr @你好帕尔"
    private val wake=Regex("^(?:hey\\s*pal|嘿泡|嘿帕尔|你好帕尔)[\\s，,。.!！:：]*",RegexOption.IGNORE_CASE)
    private val over=Regex("[\\s，,。.!！:：]*\\bover[\\s，,。.!！]*$",RegexOption.IGNORE_CASE)
    fun content(text:String)=text.trim().replace(wake,"").replace(over,"").trim()
    fun reply(text:String)=text.trim().replace(over,"").trim()
}
/** Keep two seconds before detection so 'Hey Pal, ...' can be one sentence. */
class RadioLead {
    private val chunks=ArrayDeque<FloatArray>()
    private var size=0
    fun append(samples:FloatArray) {
        chunks.addLast(samples);size+=samples.size
        while(size>32000 && chunks.size>1) size-=chunks.removeFirst().size
    }
    fun take():List<FloatArray> = chunks.toList().also { clear() }
    fun clear() { chunks.clear();size=0 }
}
/** Silence and elapsed time never hand the turn to Pal. Only OVER finishes it. */
class RadioCapture(lead:List<FloatArray> = emptyList()) {
    private val chunks=ArrayList(lead)
    private var ended=false
    fun append(samples:FloatArray) { check(!ended);chunks.add(samples) }
    fun finish():FloatArray {
        check(!ended);ended=true
        val audio=FloatArray(chunks.sumOf { it.size });var offset=0
        for(chunk in chunks) { chunk.copyInto(audio,offset);offset+=chunk.size }
        chunks.clear();return audio
    }
}
class RadioAcknowledgements {
    private val started=LinkedHashSet<String>()
    fun accept(frame:CompanionFrame.TurnStarted,voiceInputs:Set<InputId>):Boolean {
        if(frame.inputs.none(voiceInputs::contains) || !started.add(frame.request)) return false
        while(started.size>64) started.remove(started.first())
        return true
    }
}
