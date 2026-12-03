package com.hakunaa.app.core

import android.content.Context
import java.io.File

/**
 * Intelligent cache handling for Hakunaa (v0.1.249).
 *
 * User 2026-12-03: "Cache a intelligent a handle pananum" + Home Files
 * section with a Cache tab. Every tool writes its result to a temp file
 * in the app cache first (hakunaa_*), then the user saves ONE — the rest
 * stay in the cache. Those unsaved results live here until they expire.
 *
 * Rules (professional, user-approved):
 * - Cache auto-clears after a user-chosen time: 5min / 10min / 1hr /
 *   2hr / 5hr / 12hr / 24hr. DEFAULT 5 min.
 * - Expired files are deleted on app start AND when the Cache tab opens
 *   (a cycle — unwanted cache never piles up, everything stays smooth).
 * - App closed? No code runs while fully closed, so the delete happens
 *   on the NEXT app launch — the user never sees expired files and the
 *   storage is reclaimed then. Same visible effect, no background service.
 * - NEVER delete a file the user might still save — only files older
 *   than the chosen time are removed. Restore moves a file to Files.
 */
object CacheManager {

    private const val PREFS = "hakunaa_cache"
    private const val KEY_DURATION_MINS = "duration_mins"

    /** Cache durations the user can pick (minutes). Default is 5. */
    val DURATIONS_MINUTES = listOf(5, 10, 60, 120, 300, 720, 1440)

    fun durationLabel(minutes: Int): String = when (minutes) {
        5 -> "5 min"
        10 -> "10 min"
        60 -> "1 hr"
        120 -> "2 hr"
        300 -> "5 hr"
        720 -> "12 hr"
        1440 -> "24 hr"
        else -> "$minutes min"
    }

    fun getDurationMinutes(context: Context): Int {
        return try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getInt(KEY_DURATION_MINS, 5)
        } catch (_: Throwable) {
            5
        }
    }

    fun setDurationMinutes(context: Context, minutes: Int) {
        try {
            context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putInt(KEY_DURATION_MINS, minutes).apply()
        } catch (_: Throwable) {
        }
    }

    fun getDurationMs(context: Context): Long =
        getDurationMinutes(context) * 60L * 1000L

    data class CacheFile(
        val file: File,
        val displayName: String,
        val tool: String,
        val size: Long,
        val lastModified: Long
    )

    /** A tool output sitting in the cache (hakunaa_* temp files). */
    private fun isCacheFile(file: File): Boolean {
        if (!file.isFile) return false
        val name = file.name
        return name.startsWith("hakunaa_")
    }

    /** Human tool name from a cache filename, e.g. hakunaa_multi_… → "Multi". */
    fun toolNameFor(fileName: String): String {
        val rest = fileName.removePrefix("hakunaa_")
        val tool = rest.substringBefore("_").lowercase()
        return when (tool) {
            "multi" -> "Multi Compress"
            "smart" -> "Smart Compress"
            "quick" -> "Quick Compress"
            "adv" -> "Advanced Compress"
            "convert" -> "Convert"
            "rotate" -> "Rotate"
            "audio" -> "Video to Audio"
            "crop" -> "Crop"
            "cutter" -> "Cutter"
            "thumb" -> "Thumbnail"
            "wa" -> "WhatsApp Optimize"
            else -> "Video Tools"
        }
    }

    /** Clean display name, e.g. hakunaa_smart_720p_1701500000.mp4 → "Smart 720p • .mp4". */
    private fun displayNameFor(file: File): String {
        val name = file.name
        val ext = name.substringAfterLast(".", "")
        val rest = name.removePrefix("hakunaa_").substringBeforeLast(".")
        // Drop the trailing timestamp digits, keep the readable part.
        val readable = rest.replace(Regex("_?\\d{10,}.*$"), "").trim('_')
            .replace("_", " ")
        val tool = toolNameFor(name)
        return if (readable.isNotBlank() && !readable.equals(tool, ignoreCase = true)) {
            "$tool • $readable"
        } else {
            tool
        } + if (ext.isNotBlank()) " .$ext" else ""
    }

    /** All cached tool outputs, newest first. */
    fun listCacheFiles(context: Context): List<CacheFile> {
        val dir = context.cacheDir ?: return emptyList()
        val files = try {
            dir.listFiles()?.filter { isCacheFile(it) } ?: return emptyList()
        } catch (_: Throwable) {
            return emptyList()
        }
        return files.sortedByDescending { it.lastModified() }.map {
            CacheFile(it, displayNameFor(it), toolNameFor(it.name), it.length(), it.lastModified())
        }
    }

    /** Milliseconds until this file expires (<= 0 means expired). */
    fun timeLeftMs(context: Context, file: File): Long {
        val age = System.currentTimeMillis() - file.lastModified()
        return getDurationMs(context) - age
    }

    fun formatTimeLeft(ms: Long): String {
        if (ms <= 0) return "Expired"
        val mins = ms / 60000L
        return when {
            mins < 1 -> "Expires in <1 min"
            mins < 60 -> "Expires in $mins min"
            mins % 60L == 0L -> "Expires in ${mins / 60} hr"
            else -> "Expires in ${mins / 60} hr ${mins % 60} min"
        }
    }

    /** Delete every cached file older than the chosen time. Returns count deleted. */
    fun cleanExpired(context: Context): Int {
        val durationMs = getDurationMs(context)
        val now = System.currentTimeMillis()
        var deleted = 0
        val dir = context.cacheDir ?: return 0
        val files = try {
            dir.listFiles()?.filter { isCacheFile(it) } ?: return 0
        } catch (_: Throwable) {
            return 0
        }
        for (f in files) {
            try {
                if (now - f.lastModified() > durationMs) {
                    if (f.delete()) deleted++
                }
            } catch (_: Throwable) {
            }
        }
        return deleted
    }

    /** Kind + display name for restoring a cache file to Files. */
    fun restoreTarget(file: File): Pair<MediaStoreSaver.Kind, String> {
        val ext = file.name.substringAfterLast(".", "").lowercase()
        val stamp = java.text.SimpleDateFormat(
            "yyyyMMdd_HHmmss", java.util.Locale.US
        ).format(java.util.Date())
        return when (ext) {
            "mp3", "m4a", "wav", "ogg", "flac" ->
                MediaStoreSaver.Kind.AUDIO to "Hakunaa_audio_$stamp.$ext"
            "jpg", "jpeg", "png", "webp", "avif" ->
                MediaStoreSaver.Kind.IMAGE to "Hakunaa_image_$stamp.$ext"
            "pdf" ->
                MediaStoreSaver.Kind.DOCUMENT to "Hakunaa_$stamp.$ext"
            else ->
                MediaStoreSaver.Kind.VIDEO to "Hakunaa_video_$stamp.${if (ext.isBlank()) "mp4" else ext}"
        }
    }

    /** MIME type for opening a file with an external viewer. */
    fun mimeFor(file: File): String {
        return when (file.name.substringAfterLast(".", "").lowercase()) {
            "mp4", "mkv", "mov", "webm", "avi", "3gp", "m4v", "ts", "flv", "wmv", "mpg" -> "video/*"
            "mp3", "m4a", "wav", "ogg", "flac" -> "audio/*"
            "jpg", "jpeg", "png", "webp", "avif", "bmp" -> "image/*"
            "pdf" -> "application/pdf"
            else -> "*/*"
        }
    }
}
