package com.gmaingret.notes.data.repository

import com.gmaingret.notes.data.api.BulletApi
import com.gmaingret.notes.data.model.CreateBulletRequest
import com.gmaingret.notes.data.model.MoveBulletRequest
import com.gmaingret.notes.data.model.PatchBulletRequest
import com.gmaingret.notes.data.model.UndoCheckpointRequest
import com.gmaingret.notes.data.sync.PendingWrites
import com.gmaingret.notes.domain.model.Bullet
import com.gmaingret.notes.domain.model.UndoStatus
import com.gmaingret.notes.domain.repository.BulletRepository
import retrofit2.HttpException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Production implementation of [BulletRepository].
 *
 * Each network operation wraps the Retrofit call in try/catch and returns
 * Result.success / Result.failure so that ViewModels never need to handle exceptions.
 *
 * Bullet writes go through [PendingWrites]: if the phone is offline they wait for
 * the network and are sent then, instead of failing.
 *
 * [getBullets] returns bullets sorted by position ascending — consistent ordering
 * without relying on server-side ORDER BY guarantees.
 */
@Singleton
class BulletRepositoryImpl @Inject constructor(
    private val bulletApi: BulletApi,
    private val pendingWrites: PendingWrites
) : BulletRepository {

    override suspend fun getBullets(docId: String): Result<List<Bullet>> = attempt {
        bulletApi.getBullets(docId)
            .map { it.toDomain() }
            .sortedBy { it.position }
    }

    override suspend fun createBullet(request: CreateBulletRequest): Result<Bullet> =
        pendingWrites.run { attempt { bulletApi.createBullet(request).toDomain() } }

    override suspend fun patchBullet(id: String, request: PatchBulletRequest): Result<Bullet> =
        pendingWrites.run { attempt { bulletApi.patchBullet(id, request).toDomain() } }

    override suspend fun deleteBullet(id: String): Result<Unit> =
        pendingWrites.run {
            attempt {
                val response = bulletApi.deleteBullet(id)
                if (!response.isSuccessful) throw HttpException(response)
            }
        }

    override suspend fun indentBullet(id: String): Result<Bullet> =
        pendingWrites.run { attempt { bulletApi.indentBullet(id).toDomain() } }

    override suspend fun outdentBullet(id: String): Result<Bullet> =
        pendingWrites.run { attempt { bulletApi.outdentBullet(id).toDomain() } }

    override suspend fun moveBullet(id: String, request: MoveBulletRequest): Result<Bullet> =
        pendingWrites.run { attempt { bulletApi.moveBullet(id, request).toDomain() } }

    override suspend fun undo(): Result<UndoStatus> = attempt { bulletApi.undo().toDomain() }

    override suspend fun redo(): Result<UndoStatus> = attempt { bulletApi.redo().toDomain() }

    override suspend fun getUndoStatus(): Result<UndoStatus> =
        attempt { bulletApi.getUndoStatus().toDomain() }

    override suspend fun undoCheckpoint(id: String, request: UndoCheckpointRequest): Result<Unit> = attempt {
        val response = bulletApi.undoCheckpoint(id, request)
        if (!response.isSuccessful) throw HttpException(response)
    }

    private inline fun <T> attempt(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: Exception) {
        Result.failure(e)
    }
}
