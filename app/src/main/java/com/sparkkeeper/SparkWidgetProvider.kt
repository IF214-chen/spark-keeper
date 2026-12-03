package com.sparkkeeper

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Build
import android.widget.RemoteViews

/**
 * 桌面小部件：点一下直接进一键页并自动开始。
 * 用 PendingIntent.getActivity（用户点击属于用户交互，不受后台启动 Activity 限制），
 * 比从广播里 startForegroundService 稳得多。
 */
class SparkWidgetProvider : AppWidgetProvider() {

    override fun onUpdate(
        ctx: Context,
        mgr: AppWidgetManager,
        appWidgetIds: IntArray
    ) {
        for (id in appWidgetIds) {
            val v = RemoteViews(ctx.packageName, R.layout.widget_spark)
            v.setTextViewText(R.id.widget_title, "⚡ 一键续火花")
            v.setTextViewText(R.id.widget_sub, "点一下自动发")
            v.setOnClickPendingIntent(R.id.widget_root, clickIntent(ctx))
            mgr.updateAppWidget(id, v)
        }
    }

    private fun clickIntent(ctx: Context): PendingIntent {
        val i = Intent(ctx, ReminderActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra("auto", true)
        var f = PendingIntent.FLAG_UPDATE_CURRENT
        if (Build.VERSION.SDK_INT >= 23) f = f or PendingIntent.FLAG_IMMUTABLE
        return PendingIntent.getActivity(ctx, 9001, i, f)
    }
}
