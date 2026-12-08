package anitubevip

import com.lagradost.cloudstream3.plugins.BasePlugin
import com.lagradost.cloudstream3.plugins.CloudstreamPlugin

@CloudstreamPlugin
class AnitubePlugin : BasePlugin() {
    override fun load() {
        registerMainAPI(AnitubeProvider())
    }
}
