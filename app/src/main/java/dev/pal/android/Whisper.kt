package dev.pal.android
object Whisper {
    init { System.loadLibrary("pal_voice") }
    external fun open(path:String):Long
    external fun close(handle:Long)
    external fun transcribe(handle:Long,samples:FloatArray,vad:String):String
}
