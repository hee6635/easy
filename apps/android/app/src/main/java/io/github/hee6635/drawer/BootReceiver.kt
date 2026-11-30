package io.github.hee6635.drawer

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** 폰을 켜거나 앱을 업데이트하면 다시 대기 시작 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context, intent: Intent) {
        if (Prefs(ctx).ready) {
            try { SyncService.start(ctx) } catch (_: Exception) {}
        }
    }
}
