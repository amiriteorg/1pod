package app.onepod.core

// Ported from Native/OnePodCore/Sources/OnePodCore/Navigation.swift.

enum class HapticCue { selection, centerPress }

data class FeedbackEvent(val haptic: HapticCue?, val click: Boolean) {
    companion object {
        val silent = FeedbackEvent(haptic = null, click = false)
    }
}
