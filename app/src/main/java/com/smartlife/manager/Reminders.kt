package com.smartlife.manager

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import org.json.JSONArray
import org.json.JSONObject

/** كل منطق التنبيهات الأصلية: الجدولة، العرض، الإكمال، التأجيل. */
object Reminders {
    const val ACT_ALARM = "com.smartlife.manager.ALARM"
    const val ACT_DONE = "com.smartlife.manager.DONE"
    const val ACT_SNOOZE = "com.smartlife.manager.SNOOZE"
    private const val FL = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

    private fun p(c: Context) = c.getSharedPreferences("slm_native", Context.MODE_PRIVATE)

    private fun load(c: Context, name: String): MutableList<JSONObject> {
        val a = try { JSONArray(p(c).getString(name, "[]")) } catch (e: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }

    private fun store(c: Context, name: String, l: List<JSONObject>) {
        val a = JSONArray()
        l.forEach { a.put(it) }
        p(c).edit().putString(name, a.toString()).apply()
    }

    // ---------- الإعدادات ----------
    fun soundUri(c: Context): Uri? {
        val s = p(c).getString("sound", null)
        return when (s) {
            null -> RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            "" -> null
            else -> Uri.parse(s)
        }
    }
    fun setSound(c: Context, uri: Uri?) { p(c).edit().putString("sound", uri?.toString() ?: "").apply() }
    fun soundName(c: Context): String {
        val u = soundUri(c) ?: return "صامت"
        return try { RingtoneManager.getRingtone(c, u)?.getTitle(c) ?: "افتراضي" } catch (e: Exception) { "افتراضي" }
    }
    fun vibrate(c: Context) = p(c).getBoolean("vib", true)
    fun setVibrate(c: Context, v: Boolean) { p(c).edit().putBoolean("vib", v).apply() }
    fun snoozeMin(c: Context) = p(c).getInt("snooze", 10)
    fun setSnooze(c: Context, m: Int) { p(c).edit().putInt("snooze", m.coerceIn(1, 120)).apply() }
    fun canExact(c: Context) =
        Build.VERSION.SDK_INT < 31 || (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).canScheduleExactAlarms()

    // ---------- الجدولة ----------
    private fun alarmPi(c: Context, e: JSONObject): PendingIntent {
        val key = e.getString("key")
        val i = Intent(c, AlarmReceiver::class.java).setAction(ACT_ALARM)
            .setData(Uri.parse("slm://alarm/" + Uri.encode(key)))
            .putExtra("key", key).putExtra("taskId", e.getString("taskId")).putExtra("title", e.getString("title"))
        return PendingIntent.getBroadcast(c, key.hashCode(), i, FL)
    }

    private fun cancelAlarm(c: Context, e: JSONObject) {
        (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).cancel(alarmPi(c, e))
    }

    private fun schedule(c: Context, e: JSONObject) {
        val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val at = e.getLong("at")
        val pi = alarmPi(c, e)
        if (canExact(c)) {
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), FL)
            am.setAlarmClock(AlarmManager.AlarmClockInfo(at, open), pi)
        } else {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** json = {"open":[taskIds], "rem":[{key,taskId,title,at}]} يُرسل من الواجهة بعد كل حفظ. */
    fun sync(c: Context, json: String) {
        val root = JSONObject(json)
        load(c, "schedule").forEach { cancelAlarm(c, it) }
        val doneIds = load(c, "pending").filter { it.optString("act") == "done" }.map { it.optString("taskId") }.toSet()
        val open = HashSet<String>()
        root.getJSONArray("open").let { a -> for (i in 0 until a.length()) open.add(a.getString(i)) }
        val now = System.currentTimeMillis()
        val rem = root.getJSONArray("rem")
        val fresh = mutableListOf<JSONObject>()
        for (i in 0 until rem.length()) {
            val o = rem.getJSONObject(i)
            if (o.getLong("at") > now && o.getString("taskId") !in doneIds) { fresh.add(o); schedule(c, o) }
        }
        store(c, "schedule", fresh)
        // تأجيلات المهام التي اكتملت أو حُذفت داخل التطبيق
        val snz = load(c, "snz")
        val keep = mutableListOf<JSONObject>()
        for (e in snz) { if (e.getString("taskId") in open || e.getString("taskId").isEmpty()) keep.add(e) else cancelAlarm(c, e) }
        store(c, "snz", keep)
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (n in listOf("schedule", "snz")) {
            val keep = mutableListOf<JSONObject>()
            for (e in load(c, n)) {
                val at = e.getLong("at")
                if (at > now) { schedule(c, e); keep.add(e) }
                else if (at > now - 6 * 3600_000L) show(c, e.getString("key"), e.getString("taskId"), e.getString("title"))
            }
            store(c, n, keep)
        }
    }

    // ---------- العرض ----------
    private fun channel(c: Context, nm: NotificationManager): String {
        val u = soundUri(c)
        val vib = vibrate(c)
        val id = "rem_" + (u?.toString()?.hashCode() ?: 0) + "_" + vib
        if (Build.VERSION.SDK_INT >= 26) {
            nm.notificationChannels.filter { it.id.startsWith("rem_") && it.id != id }.forEach { nm.deleteNotificationChannel(it.id) }
            if (nm.getNotificationChannel(id) == null) {
                val ch = NotificationChannel(id, "تذكيرات المهام", NotificationManager.IMPORTANCE_HIGH)
                ch.description = "تنبيه منبثق مع أزرار تم وتأجيل"
                ch.setSound(u, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                ch.enableVibration(vib)
                if (vib) ch.vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
                ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                nm.createNotificationChannel(ch)
            }
        }
        return id
    }

    fun show(c: Context, key: String, taskId: String, title: String) {
        val nm = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val ch = channel(c, nm)
        val id = key.hashCode()
        fun act(a: String, rc: Int) = PendingIntent.getBroadcast(
            c, id + rc,
            Intent(c, ActionReceiver::class.java).setAction(a).setData(Uri.parse("slm://act/$a/" + Uri.encode(key)))
                .putExtra("key", key).putExtra("taskId", taskId).putExtra("title", title), FL)
        val open = PendingIntent.getActivity(
            c, id + 1,
            Intent(c, MainActivity::class.java).putExtra("taskId", taskId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), FL)
        val b = NotificationCompat.Builder(c, ch)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText("⏰ حان موعد التذكير")
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(false).setAutoCancel(false)
            .setContentIntent(open)
            .addAction(0, "✓ تم", act(ACT_DONE, 2))
            .addAction(0, "⏰ تأجيل " + snoozeMin(c) + " د", act(ACT_SNOOZE, 3))
            .setTimeoutAfter(5 * 60_000L)
        if (Build.VERSION.SDK_INT < 26) {
            soundUri(c)?.let { b.setSound(it, android.media.AudioManager.STREAM_ALARM) }
            if (vibrate(c)) b.setVibrate(longArrayOf(0, 600, 400, 600))
        }
        val n = b.build()
        n.flags = n.flags or Notification.FLAG_INSISTENT   // يكرر الصوت مثل المنبه حتى تتفاعل
        nm.notify(id, n)
    }

    fun fire(c: Context, key: String, taskId: String, title: String) {
        for (n in listOf("schedule", "snz")) store(c, n, load(c, n).filter { it.getString("key") != key })
        show(c, key, taskId, title)
    }

    // ---------- الإجراءات ----------
    fun done(c: Context, taskId: String, key: String) {
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(key.hashCode())
        if (taskId.isNotEmpty()) {
            for (n in listOf("schedule", "snz")) {
                val l = load(c, n)
                l.filter { it.getString("taskId") == taskId }.forEach { cancelAlarm(c, it) }
                store(c, n, l.filter { it.getString("taskId") != taskId })
            }
            val pe = load(c, "pending")
            pe.add(JSONObject().put("taskId", taskId).put("act", "done"))
            store(c, "pending", pe)
        }
    }

    fun snooze(c: Context, taskId: String, key: String, title: String) {
        (c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(key.hashCode())
        val at = System.currentTimeMillis() + snoozeMin(c) * 60_000L
        val e = JSONObject().put("key", "snz:$taskId:$at").put("taskId", taskId).put("title", title).put("at", at)
        val l = load(c, "snz"); l.add(e); store(c, "snz", l)
        schedule(c, e)
    }

    fun takePending(c: Context): String {
        val s = p(c).getString("pending", "[]") ?: "[]"
        p(c).edit().putString("pending", "[]").apply()
        return s
    }
}
