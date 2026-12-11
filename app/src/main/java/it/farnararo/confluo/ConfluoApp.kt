package it.farnararo.confluo

import android.app.Activity
import android.app.Application
import android.content.ComponentCallbacks2
import android.os.Bundle
import it.farnararo.confluo.data.ContactStore
import it.farnararo.confluo.data.MatrixClientManager
import it.farnararo.confluo.data.SessionStore
import it.farnararo.confluo.push.NotificationHelper
import it.farnararo.confluo.ui.components.AvatarBitmapCache
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.matrix.rustcomponents.sdk.LogLevel
import org.matrix.rustcomponents.sdk.TracingConfiguration
import org.matrix.rustcomponents.sdk.initPlatform
import java.util.concurrent.atomic.AtomicInteger

class ConfluoApp : Application() {
    /** Scope di processo per lavori brevi avviati da servizi e receiver (es. push). */
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    lateinit var sessionStore: SessionStore
        private set
    lateinit var contactStore: ContactStore
        private set
    lateinit var matrixManager: MatrixClientManager
        private set

    private val startedActivities = AtomicInteger(0)

    /** True quando almeno un'activity dell'app è visibile. */
    val isInForeground: Boolean
        get() = startedActivities.get() > 0

    override fun onCreate() {
        super.onCreate()
        org.matrix.rustsdk.Android.init(this)
        runCatching {
            initPlatform(
                TracingConfiguration(
                    // In release il tracing Rust può contenere ID di stanze e utenti: solo avvisi ed errori.
                    logLevel = if (BuildConfig.DEBUG) LogLevel.INFO else LogLevel.WARN,
                    traceLogPacks = emptyList(),
                    extraTargets = emptyList(),
                    writeToStdoutOrSystem = true,
                    writeToFiles = null,
                    sentryConfig = null,
                ),
                true,
            )
        }
        sessionStore = SessionStore(this)
        contactStore = ContactStore(this)
        matrixManager = MatrixClientManager(this, sessionStore)
        NotificationHelper.createChannel(this)
        registerActivityLifecycleCallbacks(ForegroundTracker())
    }

    @Suppress("DEPRECATION")
    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            AvatarBitmapCache.clear()
            if (::matrixManager.isInitialized) {
                matrixManager.clearMemoryCaches()
            }
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onLowMemory() {
        super.onLowMemory()
        AvatarBitmapCache.clear()
        if (::matrixManager.isInitialized) {
            matrixManager.clearMemoryCaches()
        }
    }

    private inner class ForegroundTracker : ActivityLifecycleCallbacks {
        override fun onActivityStarted(activity: Activity) {
            if (startedActivities.getAndIncrement() == 0) {
                // La sync può essere stata messa in pausa da un worker in background.
                appScope.launch {
                    matrixManager.resumeSyncIfPaused()
                }
            }
        }

        override fun onActivityStopped(activity: Activity) {
            startedActivities.updateAndGet { (it - 1).coerceAtLeast(0) }
        }

        override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
        override fun onActivityResumed(activity: Activity) = Unit
        override fun onActivityPaused(activity: Activity) = Unit
        override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        override fun onActivityDestroyed(activity: Activity) = Unit
    }
}
