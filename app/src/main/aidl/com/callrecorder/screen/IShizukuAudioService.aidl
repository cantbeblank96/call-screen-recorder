package com.callrecorder.screen;

import android.os.ParcelFileDescriptor;
import com.callrecorder.screen.IOverlayActionCallback;

interface IShizukuAudioService {
    int startCapture(in ParcelFileDescriptor writeFd, int audioSource, int sampleRate, float gain) = 1;
    void stopCapture() = 2;
    int getLastPeak() = 3;
    int getServiceUid() = 4;
    String getLastStatus() = 5;
    long getBytesWritten() = 6;
    /**
     * Checks if a VoIP call is active.
     * If weChatOnly == true, requires WeChat (com.tencent.mm) to be in top/recent tasks
     * or actively running VoIP when AudioManager is in MODE_IN_COMMUNICATION.
     */
    boolean isCallActive(boolean weChatOnly) = 7;
    /**
     * Returns current AudioManager.mode (3 = MODE_IN_COMMUNICATION).
     */
    int getAudioMode() = 8;
    /**
     * Shows a UID-2000 floating control pill marked with SKIP_SCREENSHOT so it remains
     * visible & interactive on the physical display while omitted cleanly from MediaProjection recordings.
     */
    boolean showExcludedOverlay(boolean isReplayUncommitted, in IOverlayActionCallback callback) = 9;
    void updateExcludedOverlay(String label, int audioPeak, boolean isReplayUncommitted, boolean isPaused) = 10;
    void hideExcludedOverlay() = 11;
    void destroy() = 16777114;
}
