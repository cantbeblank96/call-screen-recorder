package com.callrecorder.screen;

oneway interface IOverlayActionCallback {
    void onCommitReplay();
    void onPauseResume();
    void onStopRecording();
}
