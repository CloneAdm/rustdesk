package com.carriez.flutter_hbb

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import java.text.Collator

internal class W2VideoAppPreferences(context: Context) {
    private val prefs = context.getSharedPreferences(KEY_SHARED_PREFERENCES, Context.MODE_PRIVATE)

    val selectedOnly: Boolean
        get() = prefs.getBoolean("w2_video_selected_only", false)

    val selected: Set<String>
        get() = prefs.getStringSet("w2_video_apps", emptySet()).orEmpty()

    fun allows(packageName: String): Boolean = !selectedOnly || packageName in selected

    data class Quality(val width: Int, val height: Int, val fps: Int)

    private val resolutions = listOf(320 to 180, 480 to 270, 640 to 360)
    private val rates = listOf(5, 10)

    fun quality(): Quality {
        val size = resolutions.getOrElse(prefs.getInt("w2_video_resolution", 0)) { resolutions.first() }
        val fps = prefs.getInt("w2_video_fps", 10).takeIf { it in rates } ?: 10
        return Quality(size.first, size.second, fps)
    }

    fun showQuality(activity: Activity) {
        val current = quality()
        val rows = arrayOf(
            activity.getString(R.string.w2_video_resolution_value, current.width, current.height),
            activity.getString(R.string.w2_video_fps_value, current.fps)
        )
        AlertDialog.Builder(activity)
            .setTitle(R.string.w2_video_quality_title)
            .setItems(rows) { _, index ->
                if (index == 0) {
                    val choices = resolutions.map { "${it.first} × ${it.second}" }.toTypedArray()
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.w2_video_resolution_title)
                        .setSingleChoiceItems(choices, resolutions.indexOf(current.width to current.height)) { dialog, choice ->
                            prefs.edit().putInt("w2_video_resolution", choice).apply()
                            dialog.dismiss()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                } else {
                    val choices = rates.map { activity.getString(R.string.w2_video_fps_value, it) }.toTypedArray()
                    AlertDialog.Builder(activity)
                        .setTitle(R.string.w2_video_fps_title)
                        .setSingleChoiceItems(choices, rates.indexOf(current.fps)) { dialog, choice ->
                            prefs.edit().putInt("w2_video_fps", rates[choice]).apply()
                            dialog.dismiss()
                        }
                        .setNegativeButton(android.R.string.cancel, null)
                        .show()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun save(selectedOnly: Boolean, packages: Set<String> = selected) {
        prefs.edit().putBoolean("w2_video_selected_only", selectedOnly)
            .putStringSet("w2_video_apps", packages.toSet()).apply()
    }

    fun show(activity: Activity) {
        val options = arrayOf(
            activity.getString(R.string.w2_video_apps_all),
            activity.getString(R.string.w2_video_apps_selected)
        )
        AlertDialog.Builder(activity)
            .setTitle(R.string.w2_video_apps_title)
            .setSingleChoiceItems(options, if (selectedOnly) 1 else 0) { dialog, index ->
                dialog.dismiss()
                if (index == 0) save(false) else chooseApps(activity)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun chooseApps(activity: Activity) {
        val pm = activity.packageManager
        val home = homePackage(activity)
        val apps = listOf(Intent.CATEGORY_LEANBACK_LAUNCHER, Intent.CATEGORY_LAUNCHER)
            .flatMap { category ->
                pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0)
            }
            .distinctBy { it.activityInfo.packageName }
            .filterNot { it.activityInfo.packageName in setOf(activity.packageName, home) }
            .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
            .sortedWith { a, b -> Collator.getInstance().compare(a.second, b.second) }
        if (apps.isEmpty()) {
            AlertDialog.Builder(activity)
                .setTitle(R.string.w2_video_apps_title)
                .setMessage(R.string.w2_video_apps_empty)
                .setPositiveButton(android.R.string.ok, null)
                .show()
            return
        }

        val chosen = selected.toMutableSet()
        val duplicateLabels = apps.groupingBy { it.second }.eachCount()
        val labels = apps.map { (id, label) ->
            if (duplicateLabels[label] == 1) label else "$label ($id)"
        }.toTypedArray()
        val checks = BooleanArray(apps.size) { apps[it].first in chosen }
        AlertDialog.Builder(activity)
            .setTitle(R.string.w2_video_apps_selected)
            .setMultiChoiceItems(labels, checks) { _, index, checked ->
                val id = apps[index].first
                if (checked) chosen.add(id) else chosen.remove(id)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.w2_video_apps_apply) { _, _ -> save(true, chosen) }
            .show()
    }

    companion object {
        fun homePackage(context: Context): String? = context.packageManager.resolveActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
            PackageManager.MATCH_DEFAULT_ONLY
        )?.activityInfo?.packageName
    }
}
