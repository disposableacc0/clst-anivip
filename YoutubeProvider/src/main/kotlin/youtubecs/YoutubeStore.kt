package youtubecs

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class FollowedChannel(
    val name: String,
    val url: String,
)

object YoutubeStore {
    private const val PREFS = "youtube_cs_channels"
    private const val KEY = "channels"

    @Volatile
    private var appContext: Context? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    fun channels(): List<FollowedChannel> {
        val raw = prefs()?.getString(KEY, "[]") ?: "[]"
        val array = JSONArray(raw)
        val out = ArrayList<FollowedChannel>()
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            val url = item.optString("url")
            val name = item.optString("name")
            if (url.isNotBlank()) out.add(FollowedChannel(name.ifBlank { url }, url))
        }
        return out
    }

    fun add(channel: FollowedChannel) {
        val current = channels().toMutableList()
        if (current.any { it.url == channel.url }) return
        current.add(channel)
        save(current)
    }

    fun remove(url: String) {
        save(channels().filter { it.url != url })
    }

    private fun save(channels: List<FollowedChannel>) {
        val array = JSONArray()
        for (channel in channels) {
            array.put(
                JSONObject()
                    .put("name", channel.name)
                    .put("url", channel.url),
            )
        }
        prefs()?.edit()?.putString(KEY, array.toString())?.apply()
    }

    private fun prefs() = appContext?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
