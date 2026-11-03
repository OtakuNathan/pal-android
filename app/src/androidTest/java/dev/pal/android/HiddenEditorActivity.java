package dev.pal.android;

/** Runner-only process: no Kotlin dependency, real IME, no editable AX node. */
public final class HiddenEditorActivity extends android.app.Activity {
    @Override public void onCreate(android.os.Bundle state) {
        super.onCreate(state);
        android.widget.EditText field=new android.widget.EditText(this) {
            @Override public void onInitializeAccessibilityNodeInfo(android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(info);
                info.setEditable(false);info.setText(null);
                info.removeAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_TEXT);
            }
        };
        field.setImportantForAccessibility(android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        field.setInputType(android.text.InputType.TYPE_CLASS_TEXT);
        field.setText("seed");field.setSelection(field.getText().length());setContentView(field);
        record(field.getText().toString());
        field.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s,int start,int count,int after) {}
            @Override public void onTextChanged(CharSequence s,int start,int before,int count) {}
            @Override public void afterTextChanged(android.text.Editable text) { record(text.toString()); }
        });
        getWindow().setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        field.post(() -> {
            field.requestFocus();
            getSystemService(android.view.inputmethod.InputMethodManager.class).showSoftInput(field,0);
        });
    }
    private void record(String text) {
        try(java.io.OutputStream out=openFileOutput("editor-value",MODE_PRIVATE)) {
            out.write(text.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        } catch(java.io.IOException e) { throw new IllegalStateException(e); }
    }
}
