package ecarx.naviservice.external;

import ecarx.naviservice.external.ExternalInteraction;

/** 外部互联软件实现的回调；oneway，避免阻塞协调器主线程。 */
oneway interface INaviExternalSource {
    /** reason 同 RevocationReason.wireCode；graceMs 给出收尾宽限。 */
    void onRevoked(int reason, int graceMs);

    /** 仪表反向交互：取消/收藏/历史/搜索/缩放等。 */
    void onInteraction(in ExternalInteraction interaction);

    /** 所有权变化：0=NONE 1=FACTORY 2=EXTERNAL 3=REVOKING。 */
    void onOwnershipChanged(int state, long generation);
}
