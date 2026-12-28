package app.metastream.mobile;

import android.app.Application;
import app.metastream.core.Core;

public class MobileApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Core.init(this, BuildConfig.DEFAULT_SERVER);
    }
}
