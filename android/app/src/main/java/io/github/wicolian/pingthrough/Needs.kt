package io.github.wicolian.pingthrough

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.os.Process
import android.provider.Settings

/** What the person has to allow, in the order in which it matters. Each is one step of the setup. */
enum class Need(val label: Int, val title: Int, val why: Int, val button: Int, val icon: Int, val picture: Picture) {
    SHOW(R.string.need_show, R.string.need_show_title, R.string.need_show_why, R.string.need_show_button, R.drawable.ic_bell, Picture.START),
    SMS(R.string.need_sms, R.string.need_sms_title, R.string.need_sms_why, R.string.need_sms_button, R.drawable.ic_code, Picture.TOP),
    READ(R.string.need_read, R.string.need_read_title, R.string.need_read_why, R.string.need_read_button, R.drawable.ic_grid, Picture.LEFT),
    BATTERY(R.string.need_battery, R.string.need_battery_title, R.string.need_battery_why, R.string.need_battery_button, R.drawable.ic_moon, Picture.LOW),
}

object Needs {
    /** All that this phone can be asked for. A tablet without text messages has no SMS step. */
    fun all(context: Context): List<Need> =
        Need.entries.filter { it != Need.SMS || context.packageManager.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) }

    /** One way to read codes has to stay, and the permanent notification is not a choice. */
    fun canSkip(context: Context, need: Need) = when (need) {
        Need.SHOW -> false
        Need.READ -> canReadSms(context)
        Need.SMS, Need.BATTERY -> true
    }

    fun canRead(context: Context) = has(context, Need.READ) || canReadSms(context)

    private fun canReadSms(context: Context) =
        context.checkSelfPermission(Manifest.permission.RECEIVE_SMS) == PackageManager.PERMISSION_GRANTED

    fun has(context: Context, need: Need): Boolean = when (need) {
        Need.SHOW -> ForwardService.canShow(context)
        Need.SMS -> canReadSms(context)
        Need.READ -> if (Build.VERSION.SDK_INT >= 27) {
            context.getSystemService(NotificationManager::class.java)
                .isNotificationListenerAccessGranted(NotificationReader.component(context))
        } else {
            Settings.Secure.getString(context.contentResolver, "enabled_notification_listeners").orEmpty()
                .split(':').contains(NotificationReader.component(context).flattenToString())
        }
        Need.BATTERY -> context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)
    }

    @SuppressLint("BatteryLife")
    fun ask(activity: Activity, need: Need) = when (need) {
        Need.SHOW ->
            if (Build.VERSION.SDK_INT >= 33 && activity.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                activity.requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), need.ordinal)
            } else {
                openNotificationSettings(activity)
            }
        Need.SMS -> activity.requestPermissions(arrayOf(Manifest.permission.RECEIVE_SMS), need.ordinal)
        Need.READ -> open(
            activity,
            if (Build.VERSION.SDK_INT >= 30) {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                    Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                    NotificationReader.component(activity).flattenToString(),
                )
            } else {
                Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            },
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS),
        )
        Need.BATTERY -> open(
            activity,
            Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}")),
            Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        )
    }

    fun openNotificationSettings(activity: Activity) = open(
        activity,
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, activity.packageName),
    )

    fun openAppInfo(activity: Activity) =
        open(activity, Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${activity.packageName}")))

    /** Some phones leave out a settings page. Then the next best page opens. */
    private fun open(activity: Activity, vararg choices: Intent) {
        for (intent in choices.toList() + Intent(Settings.ACTION_SETTINGS)) {
            try {
                return activity.startActivity(intent)
            } catch (e: ActivityNotFoundException) {
                continue
            }
        }
    }

    /**
     * Since Android 15 the system may replace a notification that holds a code, unless the owner allowed this app
     * from a computer. See android/README.md.
     */
    fun canSeeHiddenCodes(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 35) return true
        return try {
            context.getSystemService(AppOpsManager::class.java).unsafeCheckOpNoThrow(
                "android:receive_sensitive_notifications", Process.myUid(), context.packageName,
            ) == AppOpsManager.MODE_ALLOWED
        } catch (e: IllegalArgumentException) { // this Android does not know the setting
            false
        }
    }
}
