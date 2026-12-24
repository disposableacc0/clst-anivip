package youtubecs

import android.content.Context
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin
import com.lagradost.cloudstream3.plugins.Plugin

@CloudstreamPlugin
class YoutubePlugin : Plugin() {
    override fun load(context: Context) {
        YoutubeStore.init(context.applicationContext)
        registerMainAPI(YoutubeProvider())
        openSettings = { ctx -> YoutubeSettings.show(ctx) }
    }
}
