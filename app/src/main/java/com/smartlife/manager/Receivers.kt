package com.smartlife.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val key = i.getStringExtra("key") ?: return
        Reminders.fire(c, key, i.getStringExtra("taskId") ?: "", i.getStringExtra("title") ?: "تذكير")
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val key = i.getStringExtra("key") ?: return
        val taskId = i.getStringExtra("taskId") ?: ""
        val title = i.getStringExtra("title") ?: "تذكير"
        when (i.action) {
            Reminders.ACT_DONE -> Reminders.done(c, taskId, key)
            Reminders.ACT_SNOOZE -> Reminders.snooze(c, taskId, key, title)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Reminders.rescheduleAll(c) }
}
