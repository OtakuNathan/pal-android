// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.view.KeyEvent

/** No clipboard contents cross the helper boundary. C preserves rich ClipData. */
internal interface ClipboardSlot<C:Any> {
    fun read():C?
    fun present():Boolean
    fun described():Boolean
    fun put(value:C?)
    fun ours(value:C):Boolean
}

internal fun <C:Any> withPasteClipboard(slot:ClipboardSlot<C>,clip:C,dispatch:()->Unit) {
    val previous=slot.read()
    check(previous!=null || (!slot.present() && !slot.described())) { "Existing clipboard is unreadable; left unchanged" }
    try {
        slot.put(clip)
        check(slot.read()?.let(slot::ours)==true) { "Clipboard write was not confirmed" }
        dispatch()
    } finally {
        // Do not overwrite a new copy made by the user while the paste ran.
        if(slot.read()?.let(slot::ours)==true) slot.put(previous)
    }
}

/** Release attempted keys even if injection fails; never select all or send Enter. */
internal fun pasteChord(emit:(Int,Int,Int)->Boolean) {
    val meta=KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
    var ctrl=false;var letter=false
    try {
        ctrl=true;check(emit(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_CTRL_LEFT,meta)) { "Ctrl key was rejected" }
        letter=true;check(emit(KeyEvent.ACTION_DOWN,KeyEvent.KEYCODE_V,meta)) { "Paste key was rejected" }
    } finally {
        try { if(letter) check(emit(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_V,meta)) { "Paste key release was rejected" } }
        finally { if(ctrl) check(emit(KeyEvent.ACTION_UP,KeyEvent.KEYCODE_CTRL_LEFT,0)) { "Ctrl release was rejected" } }
    }
}
