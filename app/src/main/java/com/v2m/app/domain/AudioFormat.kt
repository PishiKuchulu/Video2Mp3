package com.v2m.app.domain

import android.os.Build

enum class AudioFormat(
    val extension: String,
    val mimeType: String,
    val displayLabel: String,
    val minApiLevel: Int = 26,
    val defaultBitrateKbps: Int = 0
) {
    MP3(
        extension = "mp3",
        mimeType = "audio/mpeg",
        displayLabel = "MP3",
        minApiLevel = 26,
        defaultBitrateKbps = 192
    ),
    M4A(
        extension = "m4a",
        mimeType = "audio/mp4",
        displayLabel = "M4A",
        minApiLevel = 26,
        defaultBitrateKbps = 0 // 0 = Stream Copy when source is AAC (lossless & instant)
    ),
    WAV(
        extension = "wav",
        mimeType = "audio/wav",
        displayLabel = "WAV",
        minApiLevel = 26,
        defaultBitrateKbps = 0
    ),
    FLAC(
        extension = "flac",
        mimeType = "audio/flac",
        displayLabel = "FLAC",
        minApiLevel = 26,
        defaultBitrateKbps = 0
    ),
    OGG(
        extension = "ogg",
        mimeType = "audio/ogg",
        displayLabel = "OGG",
        minApiLevel = 29, // Android MediaCodec Opus encoder available from API 29
        defaultBitrateKbps = 128
    );

    val isSupportedOnDevice: Boolean
        get() = Build.VERSION.SDK_INT >= minApiLevel

    val qualityOptions: List<Int>
        get() = when (this) {
            MP3 -> listOf(BITRATE_AUTO, 128, 192, 256, 320)
            M4A -> listOf(BITRATE_AUTO, BITRATE_COPY, 128, 192, 256)
            OGG -> listOf(BITRATE_AUTO, 64, 96, 128, 192)
            WAV -> emptyList()
            FLAC -> emptyList()
        }

    fun isStreamCopy(bitrateKbps: Int): Boolean =
        this == M4A && (bitrateKbps == BITRATE_COPY || bitrateKbps == BITRATE_AUTO)

    companion object {
        const val BITRATE_AUTO = -1
        const val BITRATE_COPY = 0

        fun availableFormats(): List<AudioFormat> =
            entries.filter { it.isSupportedOnDevice }

        /**
         * Chooses a target bitrate matching the source audio quality when [BITRATE_AUTO] is selected.
         * Falls back to the format's sensible default if the source bitrate is unknown.
         */
        fun resolveAutoBitrateKbps(
            format: AudioFormat,
            sourceBitrateBps: Int,
            mono: Boolean = false
        ): Int {
            val sourceKbps = if (sourceBitrateBps > 0) sourceBitrateBps / 1000 else 0
            val channelFactor = if (mono) 0.65 else 1.0
            return when (format) {
                MP3 -> {
                    val target = if (sourceKbps > 0) (sourceKbps * channelFactor).toInt() else format.defaultBitrateKbps
                    when {
                        target <= 144 -> 128
                        target <= 224 -> 192
                        target <= 288 -> 256
                        else -> 320
                    }
                }
                M4A -> {
                    val target = if (sourceKbps > 0) (sourceKbps * channelFactor).toInt() else 192
                    when {
                        target <= 144 -> 128
                        target <= 224 -> 192
                        else -> 256
                    }
                }
                OGG -> {
                    // Opus is ~35% more efficient than AAC/MP3 at equivalent perceptual quality
                    val target = if (sourceKbps > 0) (sourceKbps * 0.65 * channelFactor).toInt() else format.defaultBitrateKbps
                    when {
                        target <= 80 -> 64
                        target <= 112 -> 96
                        target <= 160 -> 128
                        else -> 192
                    }
                }
                WAV, FLAC -> 0
            }
        }
    }
}

enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

data class ConversionSettings(
    val format: AudioFormat = AudioFormat.MP3,
    val bitrateKbps: Int = AudioFormat.MP3.defaultBitrateKbps,
    val mono: Boolean = false
)
