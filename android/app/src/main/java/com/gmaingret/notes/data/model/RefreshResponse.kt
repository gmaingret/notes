package com.gmaingret.notes.data.model

import com.google.gson.annotations.SerializedName

/**
 * Response from POST /api/auth/refresh/token.
 * Shape: { accessToken }
 *
 * The refresh token is NOT rotated — it stays valid for its full 90-day lifetime.
 * Only a new access token is returned.
 */
data class RefreshResponse(
    @SerializedName("accessToken")
    val accessToken: String,
    // Present when the server rotates refresh tokens; must replace the stored one.
    @SerializedName("refreshToken")
    val refreshToken: String? = null
)
