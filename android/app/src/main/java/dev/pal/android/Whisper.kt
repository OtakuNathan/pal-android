package dev.pal.android
object Whisper {
    init { System.loadLibrary("pal_voice") }
    external fun open(path:String):Long
    external fun close(handle:Long)
    external fun speech(samples:FloatArray,vad:String):FloatArray
    external fun transcribeSpeech(handle:Long,samples:FloatArray):String
    fun transcribe(handle:Long,samples:FloatArray,vad:String)=transcribeSpeech(handle,speech(samples,vad))
}
