package com.wingdeck

import android.content.Context
import android.content.Intent
import android.graphics.drawable.Drawable
import android.net.Uri
import android.provider.MediaStore

data class AppEntry(val label: String, val pkg: String, val activity: String) {
    /** Loaded in the background with the list; not part of equality. */
    var icon: Drawable? = null
}

object AppRepository {
    /** Every launchable app, A–Z, with icons. Call off the main thread. */
    fun load(ctx: Context): List<AppEntry> {
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(intent, 0)
            .asSequence()
            .filter { it.activityInfo.name != HomeActivity::class.java.name }
            .map { ri ->
                AppEntry(ri.loadLabel(pm).toString(), ri.activityInfo.packageName, ri.activityInfo.name).also {
                    it.icon = runCatching { ri.loadIcon(pm) }.getOrNull()
                }
            }
            .distinctBy { it.pkg + "/" + it.activity }
            .sortedBy { it.label.lowercase() }
            .toList()
    }

    /** Small-screen deck favourites: set explicitly, else most-opened (learned), else A–Z. */
    fun favorites(all: List<AppEntry>, cfg: Config, max: Int = 6): List<AppEntry> {
        val wanted = cfg.list("favorites")
        if (wanted.isNotEmpty()) return wanted.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } }.take(max)
        return byUsage(all, cfg).take(max)
    }

    /** Dock: what you pinned, else your phone / messages / browser / camera / gallery apps. */
    fun dock(ctx: Context, all: List<AppEntry>, cfg: Config): List<AppEntry> {
        val pinned = cfg.list("dock")
        if (pinned.isNotEmpty()) return pinned.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } }
        val pm = ctx.packageManager
        val roles = listOf(
            Intent(Intent.ACTION_DIAL),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_MESSAGING),
            Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")),
            Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA),
            Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_GALLERY),
        )
        val pkgs = roles.mapNotNull { runCatching { pm.resolveActivity(it, 0)?.activityInfo?.packageName }.getOrNull() }
            .filter { it != "android" }
            .distinct()
        val found = pkgs.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } }
        return (found + byUsage(all, cfg)).distinctBy { it.pkg }.take(5)
    }

    /** Home grid: what you pinned, else most-used, else a few well-known apps, else A–Z. */
    fun home(all: List<AppEntry>, cfg: Config, dock: List<AppEntry>, max: Int): List<AppEntry> {
        val pinned = cfg.list("home")
        if (pinned.isNotEmpty()) return pinned.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } }.take(max)
        val docked = dock.map { it.pkg }.toSet()
        val known = WELL_KNOWN.mapNotNull { pkg -> all.firstOrNull { it.pkg == pkg } }
        return (byUsage(all, cfg).filter { cfg.launches(it.pkg) > 0 } + known + all)
            .distinctBy { it.pkg }
            .filter { it.pkg !in docked }
            .take(max)
    }

    private fun byUsage(all: List<AppEntry>, cfg: Config) =
        all.sortedWith(compareByDescending<AppEntry> { cfg.launches(it.pkg) }.thenBy { it.label.lowercase() })

    private val WELL_KNOWN = listOf(
        "com.wingdeck", "com.google.android.youtube", "com.android.chrome", "com.google.android.apps.maps",
        "com.whatsapp", "com.reddit.frontpage", "com.microsoft.office.outlook", "com.microsoft.teams",
        "com.google.android.gm", "com.google.android.apps.photos", "com.spotify.music",
        "com.google.android.keep", "com.android.vending",
    )
}
