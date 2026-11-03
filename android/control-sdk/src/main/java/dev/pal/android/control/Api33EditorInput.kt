// SPDX-License-Identifier: MIT
package dev.pal.android.control

import android.accessibilityservice.InputMethod
import android.view.inputmethod.EditorInfo
import android.text.InputType

/** API 33+ only. This augments accessibility; it does not replace the user's IME. */
@android.annotation.TargetApi(33)
internal class Api33EditorInput(service:ControlAccessibilityService,private val sessions:EditorSessions):InputMethod(service) {
    override fun onStartInput(attribute:EditorInfo,restarting:Boolean) {
        // A restart also invalidates old commands, even if package/field id match.
        val connection=currentInputConnection
        if(connection==null) { sessions.finish();return }
        val kind=attribute.inputType and InputType.TYPE_MASK_CLASS
        val variation=attribute.inputType and InputType.TYPE_MASK_VARIATION
        val password=(kind==InputType.TYPE_CLASS_TEXT && variation in listOf(InputType.TYPE_TEXT_VARIATION_PASSWORD,InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD,InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD)) ||
            (kind==InputType.TYPE_CLASS_NUMBER && variation==InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        sessions.start(EditorDescriptor(attribute.packageName.orEmpty(),attribute.fieldId,!password && kind!=InputType.TYPE_NULL),object:EditorConnection {
            override fun read(before:Int,after:Int):EditorText?=connection.getSurroundingText(before,after,0)?.let { EditorText(it.text.toString(),it.selectionStart,it.selectionEnd,it.offset) }
            override fun commit(text:String) { connection.commitText(text,1,null) }
        })
    }
    override fun onFinishInput() { sessions.finish() }
}
