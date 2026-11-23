package ecarx.naviservice.external;

import android.os.Parcel;
import android.os.Parcelable;

/**
 * 外部互联推给 naviservice 的统一帧。字段按 frameType 分组：
 * 1=GUIDANCE 2=LANES 3=LIFECYCLE 4=TRAFFIC_LIGHT 5=STATUS。
 */
public final class ExternalNaviFrame implements Parcelable {
    public static final int TYPE_GUIDANCE = 1;
    public static final int TYPE_LANES = 2;
    public static final int TYPE_LIFECYCLE = 3;
    public static final int TYPE_TRAFFIC_LIGHT = 4;
    public static final int TYPE_STATUS = 5;
    public static final int PRESENTATION_UNCHANGED = -1;
    public static final int PRESENTATION_OFF = 0;
    public static final int PRESENTATION_ON = 1;

    public int version = 1;
    public int frameType;
    public int navigationStatus;
    public int turnId;
    public String currentRoadName;
    public String nextRoadName;
    public String destinationName;
    public int distanceToNextMeters;
    public int distanceToDestinationMeters;
    public int remainTimeSeconds;
    public int etaEpochSeconds;
    public int muteState;
    public int dayNightMode;
    public int drivingDirection;
    public int[] laneNumbers;
    public int[] laneIconIds;
    public int trafficLightStatus;
    public int trafficLightDirection;
    public int trafficLightCountdown;
    public int presentation = PRESENTATION_UNCHANGED;

    public ExternalNaviFrame() {
    }

    protected ExternalNaviFrame(Parcel in) {
        version = in.readInt();
        frameType = in.readInt();
        navigationStatus = in.readInt();
        turnId = in.readInt();
        currentRoadName = in.readString();
        nextRoadName = in.readString();
        destinationName = in.readString();
        distanceToNextMeters = in.readInt();
        distanceToDestinationMeters = in.readInt();
        remainTimeSeconds = in.readInt();
        etaEpochSeconds = in.readInt();
        muteState = in.readInt();
        dayNightMode = in.readInt();
        drivingDirection = in.readInt();
        laneNumbers = in.createIntArray();
        laneIconIds = in.createIntArray();
        trafficLightStatus = in.readInt();
        trafficLightDirection = in.readInt();
        trafficLightCountdown = in.readInt();
        presentation = in.readInt();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(version);
        dest.writeInt(frameType);
        dest.writeInt(navigationStatus);
        dest.writeInt(turnId);
        dest.writeString(currentRoadName);
        dest.writeString(nextRoadName);
        dest.writeString(destinationName);
        dest.writeInt(distanceToNextMeters);
        dest.writeInt(distanceToDestinationMeters);
        dest.writeInt(remainTimeSeconds);
        dest.writeInt(etaEpochSeconds);
        dest.writeInt(muteState);
        dest.writeInt(dayNightMode);
        dest.writeInt(drivingDirection);
        dest.writeIntArray(laneNumbers);
        dest.writeIntArray(laneIconIds);
        dest.writeInt(trafficLightStatus);
        dest.writeInt(trafficLightDirection);
        dest.writeInt(trafficLightCountdown);
        dest.writeInt(presentation);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<ExternalNaviFrame> CREATOR = new Creator<ExternalNaviFrame>() {
        @Override
        public ExternalNaviFrame createFromParcel(Parcel in) {
            return new ExternalNaviFrame(in);
        }

        @Override
        public ExternalNaviFrame[] newArray(int size) {
            return new ExternalNaviFrame[size];
        }
    };
}
