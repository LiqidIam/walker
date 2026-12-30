package com.example.walker

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.location.LocationManagerCompat
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class Check(
    val title: String,
    val ok: Boolean,
    val text: String,
    val action: String? = null,
    val intent: Intent? = null,
    val dismissable: Boolean = false
)

object SystemCheck {
    fun appDetails(ctx: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))

    private fun granted(ctx: Context, p: String) =
        ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    fun run(ctx: Context): List<Check> {
        val out = ArrayList<Check>()
        val fine = granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION)
        val coarse = granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)
        out += when {
            fine -> Check("Геолокация", true, "Точный доступ выдан")
            coarse -> Check("Геолокация", false, "Выдан только приблизительный доступ, клетки будут определяться неточно. В разрешениях выберите «Точная».", "Открыть разрешения", appDetails(ctx))
            else -> Check("Геолокация", false, "Нет доступа к геолокации, прогулка не запишется.", "Открыть разрешения", appDetails(ctx))
        }

        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        out += if (LocationManagerCompat.isLocationEnabled(lm))
            Check("Службы геолокации", true, "Включены")
        else
            Check("Службы геолокации", false, "Геолокация выключена в телефоне, GPS не будет работать.", "Открыть настройки", Intent(Settings.ACTION_LOCATION_SOURCE_SETTINGS))

        val chId = if (Repo.showNotif.value) TrackingService.CH_NORMAL else TrackingService.CH_QUIET
        val ch = ctx.getSystemService(NotificationManager::class.java).getNotificationChannel(chId)
        out += when {
            !NotificationManagerCompat.from(ctx).areNotificationsEnabled() ->
                Check("Уведомления", false, "Уведомления выключены. Настройки показа и фиксации уведомления не будут работать.", "Открыть настройки уведомлений",
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName))
            ch != null && ch.importance == NotificationManager.IMPORTANCE_NONE ->
                Check("Уведомления", false, "Уведомление о прогулке отключено в системе.", "Открыть настройки уведомления",
                    Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, ctx.packageName).putExtra(Settings.EXTRA_CHANNEL_ID, chId))
            else -> Check("Уведомления", true, "Включены")
        }

        val pm = ctx.getSystemService(Context.POWER_SERVICE) as PowerManager
        out += if (pm.isIgnoringBatteryOptimizations(ctx.packageName))
            Check("Батарея", true, "Без ограничений")
        else
            Check("Батарея", false, "Включена оптимизация батареи, телефон может остановить запись в фоне. Найдите Walker в списке и выберите «Не оптимизировать» / «Без ограничений».", "Открыть список",
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))

        if (pm.isPowerSaveMode)
            out += Check("Экономия заряда", false, "Включён режим экономии, GPS и работа в фоне могут ограничиваться.", "Открыть настройки", Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS))

        if (Build.VERSION.SDK_INT >= 28 && ctx.getSystemService(ActivityManager::class.java).isBackgroundRestricted)
            out += Check("Фоновая работа", false, "Фоновая работа приложения ограничена в настройках телефона.", "Открыть настройки приложения", appDetails(ctx))

        val t = WalkState.interruptedAt(ctx)
        if (t > 0) {
            val time = SimpleDateFormat("dd.MM HH:mm", Locale.getDefault()).format(Date(t))
            out += Check("Прошлая прогулка", false, "Прогулка была прервана системой около $time. Чаще всего причина в оптимизации батареи или ограничении фона.", dismissable = true)
        }
        return out
    }
}
