package com.example.xkb.ipc;

interface IXkbEngineCallback {
    void onStatusChanged(String statusJson);
    void onError(int code, String message);
}
