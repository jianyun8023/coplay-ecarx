package com.ecarx.sdk.policy;

public interface IMicResourceCallback {
    void onResume();
    void onAbort(int reason);
}
