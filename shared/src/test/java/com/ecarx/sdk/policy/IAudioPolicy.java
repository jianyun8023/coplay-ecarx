package com.ecarx.sdk.policy;

public interface IAudioPolicy {
    int getAudioStreamTypeForFunction(String function);
    boolean requestMic(int requestType, IMicResourceCallback callback);
    boolean releaseMic(IMicResourceCallback callback);
}
