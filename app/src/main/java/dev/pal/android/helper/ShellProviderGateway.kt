// SPDX-License-Identifier: MIT
package dev.pal.android.helper

import android.content.Context
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.os.IBinder

/** app_process is not an AMS application. Acquire a shell external-provider lease,
 * rather than asking ActivityThread to impersonate a registered app process.
 * See docs/platform-contracts.md for the two platform ABIs at this boundary. */
internal class ShellProviderGateway(private val platform:ShellPlatform) {
    private val manager=Class.forName("android.app.ActivityManager").getMethod("getService").call(null)!!
    private val managerType=Class.forName("android.app.IActivityManager")
    private val acquire=managerType.getMethod("getContentProviderExternal",String::class.java,Int::class.java,IBinder::class.java,String::class.java)
    private val release=managerType.getMethod("removeContentProviderExternalAsUser",String::class.java,IBinder::class.java,Int::class.java)
    private val providerType=Class.forName("android.content.IContentProvider")
    fun attach(authority:String,request:Bundle):Bundle? {
        val lifetime=Binder()
        val holder=acquire.call(manager,authority,platform.user,lifetime,"Pal bootstrap") ?: error("Owner provider unavailable")
        try {
            val provider=Class.forName("android.app.ContentProviderHolder").getField("provider").get(holder) ?: error("Owner provider has no transport")
            return if(Build.VERSION.SDK_INT==30) {
                providerType.getMethod("call",String::class.java,String::class.java,String::class.java,String::class.java,String::class.java,Bundle::class.java)
                    .call(provider,ShellPlatform.PACKAGE,null,authority,"attach",null,request) as Bundle?
            } else {
                val attribution=Class.forName("android.content.AttributionSource")
                val source=Context::class.java.getMethod("getAttributionSource").call(platform.context)
                providerType.getMethod("call",attribution,String::class.java,String::class.java,String::class.java,Bundle::class.java)
                    .call(provider,source,authority,"attach",null,request) as Bundle?
            }
        } finally { release.call(manager,authority,lifetime,platform.user) }
    }
}
