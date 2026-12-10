package com.androidemucs.stemtest

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest

class CacheEntry(
    val id: String,
    val dir: File,
    val title: String,
    val quality: Int,
    val stems: Int,
    val bytes: Long,
    val createdAt: Long,
    val lastUsed: Long,
    val procSec: Double,
    val durationSec: Double,
)

/**
 * Separated songs kept on disk: one folder per song+quality+model with the stem
 * files and a meta.json. Folders ending in ".tmp" are unfinished and ignored.
 */
class StemCache(context: Context) {
    private val root = File(context.filesDir, "cache").apply { mkdirs() }

    fun dir(id: String) = File(root, id)

    fun tmpDir(id: String) = File(root, "$id.tmp")

    fun has(id: String) = File(dir(id), "meta.json").isFile

    fun makeId(name: String, size: Long, quality: Int, stems: Int): String {
        val md = MessageDigest.getInstance("SHA-1")
        val h = md.digest("$name|$size".toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
        return "${h.take(12)}_q${quality}_s$stems"
    }

    private fun dirSize(d: File): Long = (d.listFiles() ?: emptyArray()).sumOf { if (it.isFile) it.length() else 0L }

    private fun read(d: File): CacheEntry? = try {
        val j = JSONObject(File(d, "meta.json").readText())
        CacheEntry(
            id = d.name,
            dir = d,
            title = j.getString("title"),
            quality = j.getInt("quality"),
            stems = j.optInt("stems", 6),
            bytes = dirSize(d),
            createdAt = j.getLong("createdAt"),
            lastUsed = j.getLong("lastUsed"),
            procSec = j.optDouble("procSec", 0.0),
            durationSec = j.optDouble("durationSec", 0.0),
        )
    } catch (e: Exception) {
        null
    }

    /** Newest used first. */
    fun list(): List<CacheEntry> =
        (root.listFiles() ?: emptyArray())
            .filter { it.isDirectory && !it.name.endsWith(".tmp") }
            .mapNotNull { read(it) }
            .sortedByDescending { it.lastUsed }

    fun writeMeta(dir: File, title: String, quality: Int, stems: Int, procSec: Double, durationSec: Double) {
        val now = System.currentTimeMillis()
        val j = JSONObject()
            .put("title", title)
            .put("quality", quality)
            .put("stems", stems)
            .put("createdAt", now)
            .put("lastUsed", now)
            .put("procSec", procSec)
            .put("durationSec", durationSec)
        File(dir, "meta.json").writeText(j.toString())
    }

    fun touch(id: String) {
        try {
            val f = File(dir(id), "meta.json")
            val j = JSONObject(f.readText())
            j.put("lastUsed", System.currentTimeMillis())
            f.writeText(j.toString())
        } catch (_: Exception) {
        }
    }

    fun delete(id: String) {
        dir(id).deleteRecursively()
    }

    fun clear() {
        (root.listFiles() ?: emptyArray()).forEach { it.deleteRecursively() }
    }

    fun cleanTmp() {
        (root.listFiles() ?: emptyArray()).filter { it.name.endsWith(".tmp") }.forEach { it.deleteRecursively() }
    }

    fun total(): Long = list().sumOf { it.bytes }

    /** Deletes the least recently used songs until the cache fits in [quotaBytes]. [keepId] is never deleted. */
    fun evict(quotaBytes: Long, keepId: String?): Int {
        val entries = list().sortedBy { it.lastUsed }
        var total = entries.sumOf { it.bytes }
        var removed = 0
        for (e in entries) {
            if (total <= quotaBytes) break
            if (e.id == keepId) continue
            e.dir.deleteRecursively()
            total -= e.bytes
            removed++
        }
        return removed
    }
}
