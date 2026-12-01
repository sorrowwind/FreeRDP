package com.freerdp.freerdpcore.utils;

import android.media.MediaCodecInfo;
import android.media.MediaCodecList;
import android.util.Log;

/** API29+ platform classification; correlate exact names with native successful-start log. */
public final class CodecDiagnostics {
    private static boolean logged;
    public static synchronized void logInventory() {
        if (logged) return;
        logged=true;
        try {
            for (MediaCodecInfo info : new MediaCodecList(MediaCodecList.REGULAR_CODECS).getCodecInfos()) {
                if (info.isEncoder()) continue;
                boolean avc=false;
                for (String type : info.getSupportedTypes()) if ("video/avc".equalsIgnoreCase(type)) avc=true;
                if (!avc) continue;
                Log.i("AH.Codec", "availableName=" + info.getName() + " canonicalName=" + info.getCanonicalName()
                      + " hardware=" + info.isHardwareAccelerated() + " softwareOnly=" + info.isSoftwareOnly());
            }
        } catch (RuntimeException ignored) {
            Log.i("AH.Codec", "platform classification unavailable; do not infer hardware from codec name");
        }
    }
}
