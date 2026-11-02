package dev.pal.android

/** Runner-only fixture: real IME editing, no editable accessibility node. */
class HiddenEditorActivity:android.app.Activity() {
    override fun onCreate(state:android.os.Bundle?) {
        super.onCreate(state)
        val field=object:android.widget.EditText(this) {
            override fun onInitializeAccessibilityNodeInfo(info:android.view.accessibility.AccessibilityNodeInfo) {
                super.onInitializeAccessibilityNodeInfo(info)
                info.isEditable=false;info.text=null
                info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT)
            }
        }.apply {
            importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            inputType=android.text.InputType.TYPE_CLASS_TEXT
            setText("seed");setSelection(text.length)
        }
        setContentView(field)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE)
        field.post { field.requestFocus();getSystemService(android.view.inputmethod.InputMethodManager::class.java).showSoftInput(field,0) }
    }
}
