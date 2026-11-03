package dev.pal.android

/** Instrumentation fixture; absent from release APKs and launcher app listings. */
class ControlFixtureActivity:android.app.Activity() {
    override fun onCreate(state:android.os.Bundle?) {
        super.onCreate(state)
        window.setSoftInputMode(android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN)
        val root=android.widget.LinearLayout(this).apply { orientation=android.widget.LinearLayout.VERTICAL;isFocusableInTouchMode=true }
        val field=android.widget.EditText(this).apply { id=android.R.id.edit;hint="测试输入" }
        val counter=android.widget.TextView(this).apply { id=android.R.id.text1;text="0" }
        var count=0
        root.addView(field);root.addView(counter)
        root.addView(android.widget.Button(this).apply { text="增加";setOnClickListener { count++;counter.text=count.toString() } })
        root.requestFocus();setContentView(root)
    }
}
