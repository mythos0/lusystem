package com.lusystem.game

import android.app.Activity
import android.app.Application
import android.os.Bundle
import com.lusystem.game.net.BtHost
import com.lusystem.game.net.NotifyCenter
import com.lusystem.game.net.ServerLink
import com.lusystem.game.premium.ItemStore
import com.lusystem.game.premium.ThemeManager
import com.lusystem.game.util.Sounds

class LuApp : Application(), Application.ActivityLifecycleCallbacks {

    @Volatile var foregroundActivities = 0
        private set
    @Volatile var currentActivity: Activity? = null

    override fun onCreate() {
        super.onCreate()
        ItemStore.init(this)
        ThemeManager.init(this)
        Sounds.init(this)
        ServerLink.init(this)
        BtHost.appContextRef = this
        registerActivityLifecycleCallbacks(this)
    }

    override fun onActivityStarted(activity: Activity) {
        currentActivity = activity
        foregroundActivities++
        if (foregroundActivities == 1) ServerLink.onAppForeground()
    }

    override fun onActivityStopped(activity: Activity) {
        foregroundActivities--
        if (foregroundActivities <= 0) {
            foregroundActivities = 0
            if (currentActivity === activity) currentActivity = null
            ServerLink.onAppBackground()
            ServerLink.sendStatus("idle", force = true)
        }
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) {}
    override fun onActivityResumed(activity: Activity) { currentActivity = activity }
    override fun onActivityPaused(activity: Activity) {}
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) {}
    override fun onActivityDestroyed(activity: Activity) {
        if (currentActivity === activity) currentActivity = null
    }
}
