package io.github.purecam.camera

import android.hardware.camera2.CameraCharacteristics
import android.annotation.SuppressLint
import android.hardware.camera2.CameraMetadata
import android.hardware.camera2.params.DynamicRangeProfiles
import android.media.MediaCodecInfo
import android.media.MediaCodecList
import android.media.MediaFormat
import android.os.Build
import android.util.Size

/** 10-bit video in HLG, the HDR format that also looks right on normal screens. Needs Android 13 and a camera that offers it. */
object HdrVideo {
    // DynamicRangeProfiles.STANDARD and HLG10, written out because older Android versions don't have the class
    const val STANDARD = 1L
    const val HLG = 2L

    private fun profiles(ch: CameraCharacteristics): DynamicRangeProfiles? {
        if (Build.VERSION.SDK_INT < 33) return null
        val caps = ch.get(CameraCharacteristics.REQUEST_AVAILABLE_CAPABILITIES) ?: return null
        if (CameraMetadata.REQUEST_AVAILABLE_CAPABILITIES_DYNAMIC_RANGE_TEN_BIT !in caps) return null
        return ch.get(CameraCharacteristics.REQUEST_AVAILABLE_DYNAMIC_RANGE_PROFILES)
    }

    fun offered(ch: CameraCharacteristics, size: Size): Boolean =
        Build.VERSION.SDK_INT >= 33 && profiles(ch)?.supportedProfiles?.contains(HLG) == true && encoder(size)

    /** Whether a normal viewfinder and a 10-bit recording can come from the same frame. */
    @SuppressLint("WrongConstant") // HLG is DynamicRangeProfiles.HLG10
    fun mixes(ch: CameraCharacteristics): Boolean {
        if (Build.VERSION.SDK_INT < 33) return false
        val with = profiles(ch)?.getProfileCaptureRequestConstraints(HLG) ?: return false
        return with.isEmpty() || STANDARD in with
    }

    private fun encoder(size: Size): Boolean = runCatching {
        MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c ->
            c.isEncoder && MediaFormat.MIMETYPE_VIDEO_HEVC in c.supportedTypes &&
                c.getCapabilitiesForType(MediaFormat.MIMETYPE_VIDEO_HEVC).let { caps ->
                    caps.profileLevels.any { it.profile == MediaCodecInfo.CodecProfileLevel.HEVCProfileMain10 } &&
                        caps.videoCapabilities.isSizeSupported(size.width, size.height)
                }
        }
    }.getOrDefault(false)

    fun level(size: Size, fps: Int): Int = when {
        size.width >= 3840 && fps > 30 -> MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel51
        size.width >= 3840 -> MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel5
        else -> MediaCodecInfo.CodecProfileLevel.HEVCMainTierLevel41
    }
}
