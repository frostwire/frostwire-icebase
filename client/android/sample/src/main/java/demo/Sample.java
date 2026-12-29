package demo;

import android.app.Application;
import com.frostwire.icebase.IcebaseAndroid;

public final class Sample extends Application {
    @Override public void onCreate() {
        super.onCreate();
        IcebaseAndroid.configure(this).url("https://reports.invalid").app("android").mapIds(true).install();
    }
}
