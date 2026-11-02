// SPDX-License-Identifier: MIT
package dev.pal.android

import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import dev.pal.android.control.ControlAccessibilityService

object AccessibilityStatus {
    fun configured(context:Context):Boolean {
        val component=ComponentName(context,ControlAccessibilityService::class.java)
        return Settings.Secure.getString(context.contentResolver,Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').any { ComponentName.unflattenFromString(it)==component }
    }
}
