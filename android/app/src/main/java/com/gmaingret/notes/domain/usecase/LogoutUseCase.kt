package com.gmaingret.notes.domain.usecase

import com.gmaingret.notes.data.local.BulletCache
import com.gmaingret.notes.domain.repository.AuthRepository
import javax.inject.Inject

class LogoutUseCase @Inject constructor(
    private val authRepository: AuthRepository,
    private val bulletCache: BulletCache
) {
    suspend operator fun invoke() {
        authRepository.logout()
        // Offline copies belong to this account only.
        bulletCache.clear()
    }
}
