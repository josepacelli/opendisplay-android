package io.github.josepacelli.opendisplay

import android.Manifest
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.hardware.usb.UsbAccessory
import android.hardware.usb.UsbManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.util.Rational
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import com.google.android.play.core.appupdate.AppUpdateInfo
import com.google.android.play.core.appupdate.AppUpdateManager
import com.google.android.play.core.appupdate.AppUpdateManagerFactory
import com.google.android.play.core.appupdate.AppUpdateOptions
import com.google.android.play.core.install.model.AppUpdateType
import com.google.android.play.core.install.model.UpdateAvailability
import io.github.josepacelli.opendisplay.net.PhoneReceiver
import io.github.josepacelli.opendisplay.service.ReceiverService
import io.github.josepacelli.opendisplay.ui.ReceiverScreen
import io.github.josepacelli.opendisplay.ui.theme.OpenDisplayTheme
import io.github.josepacelli.opendisplay.util.Log
import kotlinx.coroutines.flow.combine

/**
 * Thin UI host: the actual [PhoneReceiver] session lives in [ReceiverService]
 * (a foreground service) so it survives this Activity being recreated or
 * killed under memory pressure — this class only starts that service, binds
 * to read its [PhoneReceiver], and forwards panel-size changes to it.
 */
class MainActivity : ComponentActivity() {

    private var boundReceiver by mutableStateOf<PhoneReceiver?>(null)
    private var bound = false

    /** Tracks the Mac connection so [onUserLeaveHint] knows whether leaving the
     * app should auto-enter picture-in-picture (#51). */
    private var sessionConnected = false

    /** User's Settings choice for auto Picture-in-Picture (#53); [onUserLeaveHint]
     * checks this before entering PiP. */
    private var pipEnabled = true

    /** Accessory received before the service finished binding; opened once bound. */
    private var pendingAccessory: UsbAccessory? = null

    /** The accessory that already served a session: one attachment is one session
     * (PROTOCOL.md §2.3), so it isn't reopened until the cable detaches. */
    private var usedAccessory: UsbAccessory? = null

    private val accessoryDetached = object : BroadcastReceiver() {
        /** @param context unused.
         * @param intent `USB_ACCESSORY_DETACHED`, unused: only one accessory is ever served. */
        override fun onReceive(context: Context?, intent: Intent?) {
            usedAccessory = null
        }
    }

    /** Binds this Activity to [ReceiverService], surfacing its [PhoneReceiver] as [boundReceiver]. */
    private val connection = object : ServiceConnection {
        /** @param name the connected component, unused.
         * @param service the [ReceiverService.LocalBinder] from the service. */
        override fun onServiceConnected(name: ComponentName?, service: IBinder?) {
            val receiver = (service as? ReceiverService.LocalBinder)?.receiver ?: return
            reportPanelSize(receiver)
            boundReceiver = receiver
            openPendingAccessory(receiver)
        }

        /** @param name the disconnected component, unused. */
        override fun onServiceDisconnected(name: ComponentName?) {
            boundReceiver = null
        }
    }

    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) {}

    private val appUpdateManager: AppUpdateManager by lazy { AppUpdateManagerFactory.create(this) }

    /** Update info returned by Google Play, kept until the user taps the update prompt. */
    private var pendingUpdateInfo: AppUpdateInfo? = null

    /** Whether Google Play reports a newer release ready to install. */
    private var updateAvailable by mutableStateOf(false)

    private val playUpdateLauncher =
        registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) {
            pendingUpdateInfo = null
            checkPlayUpdate()
        }

    /** Asks Google Play whether a newer version is published and records the result so the UI
     * can surface a non-blocking update prompt instead of interrupting startup. Resumes an
     * immediate flow that the user already started if the app returns mid-update. */
    private fun checkPlayUpdate() {
        appUpdateManager.appUpdateInfo.addOnSuccessListener { info ->
            val immediateAllowed = info.isUpdateTypeAllowed(AppUpdateType.IMMEDIATE)
            when (info.updateAvailability()) {
                UpdateAvailability.DEVELOPER_TRIGGERED_UPDATE_IN_PROGRESS -> if (immediateAllowed) {
                    pendingUpdateInfo = null
                    appUpdateManager.startUpdateFlowForResult(
                        info,
                        playUpdateLauncher,
                        AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                    )
                }
                UpdateAvailability.UPDATE_AVAILABLE -> {
                    pendingUpdateInfo = if (immediateAllowed) info else null
                    updateAvailable = true
                }
                else -> {
                    pendingUpdateInfo = null
                    updateAvailable = false
                }
            }
        }
    }

    /** Starts Google Play's in-app update flow for the pending release, falling back to opening
     * the app's Play Store listing if the flow isn't available. */
    private fun startPlayUpdate() {
        val info = pendingUpdateInfo
        if (info != null) {
            pendingUpdateInfo = null
            val started = runCatching {
                appUpdateManager.startUpdateFlowForResult(
                    info,
                    playUpdateLauncher,
                    AppUpdateOptions.defaultOptions(AppUpdateType.IMMEDIATE),
                )
            }.getOrDefault(false)
            if (started) return
        }
        val storeIntent = Intent(
            Intent.ACTION_VIEW,
            "https://play.google.com/store/apps/details?id=$packageName".toUri(),
        )
        runCatching { startActivity(storeIntent) }
    }

    /** The cable arrived while the app was already open (see `singleTop`).
     * @param intent the new intent, possibly carrying a USB accessory extra. */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeAccessory(intent)
    }

    /** Stashes [intent]'s accessory extra, if any, and opens it right away if the
     * service is already bound — otherwise [onServiceConnected] picks it up later.
     * @param intent the launch or new intent to check for a USB accessory extra. */
    private fun takeAccessory(intent: Intent?) {
        val accessory = intent?.usbAccessory() ?: return
        pendingAccessory = accessory
        boundReceiver?.let { openPendingAccessory(it) }
    }

    /** Opens [pendingAccessory] (if still set) and hands its file descriptor to [receiver].
     * @param receiver the bound session to attach the accessory to. */
    private fun openPendingAccessory(receiver: PhoneReceiver) {
        val accessory = pendingAccessory ?: return
        pendingAccessory = null
        if (accessory == usedAccessory) {
            Log.info("USB accessory already served a session — waiting for a new attachment")
            return
        }
        val manager = getSystemService(UsbManager::class.java)
        val descriptor = if (manager?.hasPermission(accessory) == true) {
            try {
                manager.openAccessory(accessory)
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: SecurityException) {
                null
            }
        } else {
            null
        }
        if (descriptor == null) {
            Log.warn("USB accessory vanished before it could be opened")
            return
        }
        if (receiver.attachAccessory(descriptor)) usedAccessory = accessory
    }

    /** [UsbManager.EXTRA_ACCESSORY], via the type-safe overload on API 33+.
     * @return the attached [UsbAccessory], or `null` if this intent doesn't carry one. */
    private fun Intent.usbAccessory(): UsbAccessory? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            getParcelableExtra(UsbManager.EXTRA_ACCESSORY, UsbAccessory::class.java)
        } else {
            @Suppress("DEPRECATION")
            getParcelableExtra(UsbManager.EXTRA_ACCESSORY)
        }

    /** Starts/binds [ReceiverService] and hosts the Compose UI.
     * @param savedInstanceState unused — this activity keeps no saved state of its own. */
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        requestNotificationPermissionIfNeeded()

        ContextCompat.registerReceiver(
            this,
            accessoryDetached,
            IntentFilter(UsbManager.ACTION_USB_ACCESSORY_DETACHED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        takeAccessory(intent)

        val serviceIntent = Intent(this, ReceiverService::class.java)
        startForegroundService(serviceIntent)
        bindService(serviceIntent, connection, Context.BIND_AUTO_CREATE)
        bound = true

        setContent {
            OpenDisplayTheme {
                val receiver = boundReceiver
                if (receiver == null) {
                    Box(modifier = Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
                        Text(
                            text = stringResource(R.string.status_starting),
                            color = Color.White,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.align(Alignment.Center),
                        )
                    }
                } else {
                    LaunchedEffect(receiver) {
                        combine(receiver.connected, receiver.immersiveFullscreen, ::Pair)
                            .collect { (connected, immersiveFullscreen) ->
                                sessionConnected = connected
                                if (connected) {
                                    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                } else {
                                    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                                }
                                applyImmersiveFullscreen(connected && immersiveFullscreen)
                            }
                    }
                    LaunchedEffect(receiver) {
                        receiver.pipEnabled.collect { pipEnabled = it }
                    }
                    ReceiverScreen(
                        receiver = receiver,
                        updateAvailable = updateAvailable,
                        onUpdateClick = ::startPlayUpdate,
                    )
                }
            }
        }
    }

    /** Refreshes Play's update status when returning to the app, clearing the notice after an
     * update or resuming an in-app flow the user already kicked off. */
    override fun onResume() {
        super.onResume()
        checkPlayUpdate()
    }

    /** Rotation/multi-window changes handled in-place (`android:configChanges` in the
     * manifest) — re-reports the panel size instead of recreating the Activity.
     * @param newConfig the new device configuration. */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        Log.info("configuration changed — re-reporting panel size")
        boundReceiver?.let { reportPanelSize(it) }
    }

    /** Auto-enters picture-in-picture when the user leaves to another app or the
     * home screen while a Mac is connected — same behavior as a video app like
     * Netflix (#51). Touch/scroll forwarding naturally stops in PiP: the system
     * owns that window, so it's view-only until the user taps back in. */
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (!sessionConnected || !pipEnabled) return
        if (!packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)) return
        enterPictureInPictureMode(pictureInPictureParams())
    }

    /** Sized to the current session's aspect ratio, via [pipAspectRatio]. */
    private fun pictureInPictureParams(): PictureInPictureParams {
        val receiver = boundReceiver
        val (numerator, denominator) = pipAspectRatio(
            receiver?.devicePixelsWide ?: 0,
            receiver?.devicePixelsHigh ?: 0,
        )
        return PictureInPictureParams.Builder().setAspectRatio(Rational(numerator, denominator)).build()
    }

    /** Unbinds from [ReceiverService], if bound — the service itself keeps running. */
    override fun onDestroy() {
        unregisterReceiver(accessoryDetached)
        if (bound) {
            unbindService(connection)
            bound = false
        }
        super.onDestroy()
    }

    /** POST_NOTIFICATIONS is a runtime permission from API 33 (Tiramisu) on —
     * without asking, a fresh install defaults it to denied and the
     * foreground service's status notification (#22) just silently never
     * shows, with no indication to the user anything's missing (issue #24). */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Hides (or restores) the status/navigation bars for immersive fullscreen (#45) —
     * transiently reachable with a swipe from the edge while hidden.
     * @param hidden whether the system bars should be hidden right now. */
    private fun applyImmersiveFullscreen(hidden: Boolean) {
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        if (hidden) {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(WindowInsetsCompat.Type.systemBars())
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars())
        }
    }

    /**
     * `WindowManager.currentWindowMetrics` (API 30+, verified against the
     * platform SDK — not a Jetpack dependency) reports the actual window
     * bounds, which is what matters for multi-window/split-screen on a
     * tablet; the old `DisplayMetrics` path reports the *display*, which is
     * wrong there. Falls back to `DisplayMetrics` below API 30 (minSdk 26).
     *
     * @param receiver the session to report this Activity's current panel size to.
     */
    private fun reportPanelSize(receiver: PhoneReceiver) {
        val density = resources.displayMetrics.density.toDouble()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager.currentWindowMetrics
            val bounds = metrics.bounds
            receiver.setPanelSize(bounds.width(), bounds.height(), density)
        } else {
            @Suppress("DEPRECATION")
            val metrics = resources.displayMetrics
            receiver.setPanelSize(metrics.widthPixels, metrics.heightPixels, density)
        }
    }
}
