package run.jianyun.coplay.media
import org.junit.Test
class DownlinkPcmDeviceTest {
    @Test fun ownedBuffer() = DownlinkPcmContract.lpcmBufferAndSynchronousBorrow()
    @Test fun codecs() = DownlinkPcmContract.codecPlansAndOpusPreSkip()
    @Test fun reentrantFeedAndClose() = DownlinkPcmContract.nestedFeedAndCloseKeepTheOuterPcmValid()
}
