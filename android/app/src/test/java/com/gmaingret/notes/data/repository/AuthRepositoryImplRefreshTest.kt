package com.gmaingret.notes.data.repository

import com.gmaingret.notes.data.api.AuthApi
import com.gmaingret.notes.data.api.RefreshTokenRequest
import com.gmaingret.notes.data.local.TokenStore
import com.gmaingret.notes.data.model.RefreshResponse
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The server rotates refresh tokens: each refresh revokes the old token and returns
 * its successor. If the client keeps the old one, the next refresh fails and the
 * user is logged out.
 */
class AuthRepositoryImplRefreshTest {

    private val authApi = mockk<AuthApi>()
    private val tokenStore = mockk<TokenStore>(relaxed = true)
    private val repo = AuthRepositoryImpl(authApi, tokenStore)

    @Test
    fun `refresh stores the rotated refresh token`() = runTest {
        coEvery { tokenStore.getRefreshToken() } returns "old-refresh"
        coEvery { authApi.refresh(RefreshTokenRequest("old-refresh")) } returns
            RefreshResponse(accessToken = "new-access", refreshToken = "new-refresh")

        assertTrue(repo.refresh().isSuccess)

        coVerify { tokenStore.saveAccessToken("new-access") }
        coVerify { tokenStore.saveRefreshToken("new-refresh") }
    }

    @Test
    fun `refresh keeps the stored token when the server does not rotate`() = runTest {
        coEvery { tokenStore.getRefreshToken() } returns "old-refresh"
        coEvery { authApi.refresh(any()) } returns RefreshResponse(accessToken = "new-access")

        assertTrue(repo.refresh().isSuccess)

        coVerify(exactly = 0) { tokenStore.saveRefreshToken(any()) }
    }
}
