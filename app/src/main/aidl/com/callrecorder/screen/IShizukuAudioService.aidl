package com.callrecorder.screen;

import android.os.ParcelFileDescriptor;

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
    void destroy() = 16777114;
}
