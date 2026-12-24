package com.example.skydive.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

data class SkydivePrefsState(
    val shareConsent: Boolean = false,
    val quickLaunchEnabled: Boolean = true,
    val hideReplyPreviews: Boolean = false,
)

class SkydivePreferences(context: Context) {
    private val prefs = context.getSharedPreferences("skydive_prefs", Context.MODE_PRIVATE)

    private val _state = MutableStateFlow(read())
    val state: StateFlow<SkydivePrefsState> = _state.asStateFlow()

    private fun read() = SkydivePrefsState(
        shareConsent = prefs.getBoolean(KEY_SHARE_CONSENT, false),
        quickLaunchEnabled = !prefs.getBoolean(KEY_LAUNCH_DISABLED, false),
        hideReplyPreviews = prefs.getBoolean(KEY_HIDE_PREVIEWS, false),
    )

    fun setShareConsent(value: Boolean) {
        prefs.edit().putBoolean(KEY_SHARE_CONSENT, value).apply()
        _state.value = _state.value.copy(shareConsent = value)
    }

    fun setQuickLaunchEnabled(enabled: Boolean) {
        prefs.edit().putBoolean(KEY_LAUNCH_DISABLED, !enabled).apply()
        _state.value = _state.value.copy(quickLaunchEnabled = enabled)
    }

    fun setHideReplyPreviews(hidden: Boolean) {
        prefs.edit().putBoolean(KEY_HIDE_PREVIEWS, hidden).apply()
        _state.value = _state.value.copy(hideReplyPreviews = hidden)
    }

    private companion object {
        const val KEY_SHARE_CONSENT = "skydive.shareConsent.v2"
        const val KEY_LAUNCH_DISABLED = "launch.disabled"
        const val KEY_HIDE_PREVIEWS = "replies.private"
    }
}
