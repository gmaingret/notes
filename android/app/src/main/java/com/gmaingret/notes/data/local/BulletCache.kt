package com.gmaingret.notes.data.local

import android.content.Context
import com.gmaingret.notes.domain.model.Bullet
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Last known bullets of each document, kept in app-private storage so a document
 * opens instantly and stays readable offline. Optimistic placeholders
 * ("temp-" ids) are never written.
 */
@Singleton
class BulletCache internal constructor(private val dir: File) {

    @Inject
    constructor(@ApplicationContext context: Context) : this(File(context.filesDir, "bullet_cache"))

    private val gson = Gson()
    private val type = object : TypeToken<List<Bullet>>() {}.type

    suspend fun read(documentId: String): List<Bullet>? = withContext(Dispatchers.IO) {
        val file = fileFor(documentId)
        if (!file.exists()) return@withContext null
        try {
            gson.fromJson<List<Bullet>>(file.readText(), type)
        } catch (_: Exception) {
            null
        }
    }

    suspend fun write(documentId: String, bullets: List<Bullet>) = withContext(Dispatchers.IO) {
        dir.mkdirs()
        val tmp = File(dir, "${safeName(documentId)}.tmp")
        tmp.writeText(gson.toJson(bullets.filterNot { it.id.startsWith("temp-") }))
        tmp.renameTo(fileFor(documentId))
        Unit
    }

    /** Called on logout so the next account never sees this one's notes. */
    suspend fun clear() = withContext(Dispatchers.IO) {
        dir.deleteRecursively()
        Unit
    }

    private fun fileFor(documentId: String) = File(dir, "${safeName(documentId)}.json")
    private fun safeName(id: String) = id.replace(Regex("[^A-Za-z0-9-]"), "_")
}
