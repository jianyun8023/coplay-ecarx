package ecarx.naviservice.external;

import android.os.Parcel;
import android.os.Parcelable;

/** 仪表反向交互 payload。action 语义同 INaviInteraction.ACTION_*。 */
public final class ExternalInteraction implements Parcelable {
    public int action;
    public String addressName;
    public String cityName;
    public String fullAddress;
    public double latitude;
    public double longitude;

    public ExternalInteraction() {
    }

    protected ExternalInteraction(Parcel in) {
        action = in.readInt();
        addressName = in.readString();
        cityName = in.readString();
        fullAddress = in.readString();
        latitude = in.readDouble();
        longitude = in.readDouble();
    }

    @Override
    public void writeToParcel(Parcel dest, int flags) {
        dest.writeInt(action);
        dest.writeString(addressName);
        dest.writeString(cityName);
        dest.writeString(fullAddress);
        dest.writeDouble(latitude);
        dest.writeDouble(longitude);
    }

    @Override
    public int describeContents() {
        return 0;
    }

    public static final Creator<ExternalInteraction> CREATOR = new Creator<ExternalInteraction>() {
        @Override
        public ExternalInteraction createFromParcel(Parcel in) {
            return new ExternalInteraction(in);
        }

        @Override
        public ExternalInteraction[] newArray(int size) {
            return new ExternalInteraction[size];
        }
    };
}
