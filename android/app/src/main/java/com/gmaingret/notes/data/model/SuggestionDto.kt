package com.gmaingret.notes.data.model

import com.google.gson.annotations.SerializedName

/** One "add again" suggestion: a past item of a list and how often it was added. */
data class SuggestionDto(
    @SerializedName("content") val content: String,
    @SerializedName("count") val count: Int
)
