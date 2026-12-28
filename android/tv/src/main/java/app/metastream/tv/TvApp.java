package app.metastream.tv;

import android.app.Application;
import app.metastream.core.Core;

public class TvApp extends Application {
    @Override
    public void onCreate() {
        super.onCreate();
        Core.init(this, app.metastream.tv.BuildConfig.DEFAULT_SERVER);
    }
}
