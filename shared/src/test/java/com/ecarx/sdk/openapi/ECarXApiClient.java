package com.ecarx.sdk.openapi;

public abstract class ECarXApiClient {
    public interface Callback { void onAPIReady(boolean ready); }
}
