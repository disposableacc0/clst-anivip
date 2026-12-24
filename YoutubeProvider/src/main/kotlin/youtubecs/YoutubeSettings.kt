package youtubecs

import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelExtractor

object YoutubeSettings {
    private val main = Handler(Looper.getMainLooper())

    fun show(context: Context) {
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 24, 48, 8)
        }
        val hint = TextView(context).apply {
            text = "Cole a URL do canal, o @ ou o nome. Os vídeos entram na página inicial, do mais novo para o mais antigo."
        }
        val input = EditText(context).apply {
            this.hint = "https://www.youtube.com/@canal"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
        }
        val add = Button(context).apply { text = "Adicionar canal" }
        val list = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }

        root.addView(hint)
        root.addView(input)
        root.addView(add)
        root.addView(list)

        val scroll = ScrollView(context).apply { addView(root) }
        val dialog = AlertDialog.Builder(context)
            .setTitle("YouTube")
            .setView(scroll)
            .setPositiveButton("Fechar", null)
            .create()

        fun render() {
            list.removeAllViews()
            val channels = YoutubeStore.channels()
            if (channels.isEmpty()) {
                list.addView(TextView(context).apply { text = "Nenhum canal adicionado." })
                return
            }
            for (channel in channels) {
                val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(
                    TextView(context).apply {
                        text = channel.name
                        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                    },
                )
                row.addView(
                    Button(context).apply {
                        text = "Remover"
                        setOnClickListener {
                            YoutubeStore.remove(channel.url)
                            render()
                        }
                    },
                )
                list.addView(row)
            }
        }

        add.setOnClickListener {
            val raw = input.text?.toString().orEmpty().trim()
            if (raw.isEmpty()) {
                Toast.makeText(context, "Informe o canal.", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            add.isEnabled = false
            Thread {
                val result = runCatching { resolveChannel(raw) }
                main.post {
                    add.isEnabled = true
                    result.onSuccess { channel ->
                        YoutubeStore.add(channel)
                        input.setText("")
                        render()
                        Toast.makeText(context, "Canal adicionado: ${channel.name}", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(context, "Não achei esse canal.", Toast.LENGTH_SHORT).show()
                    }
                }
            }.start()
        }

        render()
        dialog.show()
    }

    private fun resolveChannel(raw: String): FollowedChannel {
        val url = normalize(raw)
        val extractor: ChannelExtractor = ServiceList.YouTube.getChannelExtractor(url)
        extractor.fetchPage()
        val name = extractor.name?.ifBlank { raw } ?: raw
        val canonical = extractor.url?.ifBlank { url } ?: url
        return FollowedChannel(name, canonical)
    }

    fun normalize(raw: String): String {
        val value = raw.trim()
        if (value.startsWith("http://") || value.startsWith("https://")) return value
        if (value.startsWith("@")) return "https://www.youtube.com/$value"
        if (value.startsWith("UC") && value.length >= 22) return "https://www.youtube.com/channel/$value"
        return "https://www.youtube.com/@${value.removePrefix("@")}"
    }
}
