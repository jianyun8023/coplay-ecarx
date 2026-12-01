package com.ecarx.xui.adaptapi.device.daynigntmode;

public interface IDayNightMode {
    int getDayNight();
    int getDayNightMode();
    boolean registerDayNightModeCallBack(IDayNightChangeCallBack callback);
    boolean unregisterDayNigntModeCallBack(IDayNightChangeCallBack callback);

    interface IDayNightChangeCallBack {
        void onDayNightChanged(int value);
        void onDayNightModeChange(int value);
    }
}
