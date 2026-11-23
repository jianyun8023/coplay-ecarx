package ecarx.naviservice.external;

import android.app.PendingIntent;
import android.os.IBinder;
import ecarx.naviservice.external.ExternalNaviFrame;
import ecarx.naviservice.external.INaviExternalSource;

/**
 * 通用外部互联注册接口：互联软件注册进来，naviservice 作为唯一写者
 * 统一驱动 DIM + 桌面卡；不绑定具体产品。
 */
interface INaviExternalSourceRegistry {
    int getContractVersion();

    /**
     * @param sourceId    稳定标识（包名/产品名）
     * @param capabilities GUIDANCE=1 PRESENTATION=2 LIFECYCLE=4 INTERACTION=8 WIDGET=16
     * @param token       owner binder，用于 linkToDeath
     * @param callback    撤销/交互回调
     * @param launchIntent 桌面导航卡点击时跳转的窗口（PendingIntent）
     * @return generation（>0 成功；0 拒绝）
     */
    int registerSource(String sourceId, int capabilities, IBinder token,
                       INaviExternalSource callback, in PendingIntent launchIntent);

    void unregisterSource(String sourceId, long generation);

    void renewSource(String sourceId, long generation);

    /** 推一帧导航数据；frameType 决定按引导/车道/红绿灯/生命周期处理。 */
    void pushFrame(String sourceId, long generation, in ExternalNaviFrame frame);

    void clearNavigation(String sourceId, long generation);

    /** 调试/兜底：直接拉起已注册窗口。 */
    void requestWindow(String sourceId, long generation);
}
