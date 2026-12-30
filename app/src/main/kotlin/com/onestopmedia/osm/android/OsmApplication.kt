package com.onestopmedia.osm.android

import android.app.Application
import com.onestopmedia.osm.designsystem.OsmImageLoaderFactory

class OsmApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        OsmImageLoaderFactory.get(this, "OSM-Android/${BuildConfig.VERSION_NAME} (Android)")
    }
}
