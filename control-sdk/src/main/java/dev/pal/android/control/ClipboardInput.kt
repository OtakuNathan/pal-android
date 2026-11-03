// SPDX-License-Identifier: MIT
package dev.pal.android.control

/** Window ownership is checked, but a key dispatch cannot attest text insertion. */
internal class ClipboardInput(private val scope:(Workspace,String)->Unit) {
    fun write(w:Workspace,action:Action.Paste):StepReceipt {
        try { w.checkAlive();scope(w,action.packageName);w.checkAlive() }
        catch(e:Exception) { return StepReceipt.Rejected(e.asFault()) }
        return try {
            w.paste(action.packageName,action.text)
            w.checkAlive()
            StepReceipt.Indeterminate(Fault(FaultCode.INPUT_UNVERIFIED,"Ctrl+V was dispatched once. Inspect a screenshot to confirm the field contents; do not repeat the paste blindly."))
        } catch(e:Exception) {
            // Once the helper call starts, an exception cannot prove no keys ran.
            StepReceipt.Indeterminate(e.asFault())
        }
    }
}
