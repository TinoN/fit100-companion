package app.fit100companion

import android.app.Activity
import android.app.Application
import android.os.Bundle
import app.fit100companion.meditation.MeditationServiceHost
import app.fit100companion.meditation.MeditationSits
import app.fit100companion.sync.SyncServiceHost
import app.fit100companion.sync.WatchController

class Fit100App : Application(), SyncServiceHost, MeditationServiceHost {
    val container: AppContainer by lazy { AppContainer.create(this) }

    override val meditationSits: MeditationSits get() = container.meditationSits

    /** The app's screens that are started, so visible to the user. */
    private var startedActivities = 0

    override val syncController: WatchController get() = container.watch

    override val inForeground: Boolean get() = startedActivities > 0

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(
            object : ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities++
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities--
                }

                override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
                override fun onActivityResumed(activity: Activity) = Unit
                override fun onActivityPaused(activity: Activity) = Unit
                override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
