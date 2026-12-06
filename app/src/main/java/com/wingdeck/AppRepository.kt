package com.wingdeck

import android.content.Context
import android.content.Intent

data class AppEntry(val label: String, val pkg: String, val activity: String)

object AppRepository {
    fun load(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .asSequence()
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
            .distinctBy { it.pkg + "/" + it.activity }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    /** Favourites you set explicitly, else the apps you open most (learned), else A–Z. */
    fun favorites(all: List<AppEntry>, cfg: Config, max: Int = 6): List<AppEntry> {
        val wanted = cfg.str("favorites").split(",").map { it.trim() }.filter { it.isNotEmpty() }
        if (wanted.isNotEmpty()) return wanted.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } }.take(max)
        return all.sortedWith(compareByDescending<AppEntry> { cfg.launches(it.pkg) }.thenBy { it.label.lowercase() })
            .take(max)
    }
}
