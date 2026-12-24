package top.dzhz.plugin.pkxdt

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

internal object PkxdtHttp {
    private val redirects = setOf(301, 302, 303, 307, 308)
    private val userAgent = "DZHZ/${BuildConfig.VERSION_NAME} (pkxdt-plugin)"

    fun <T> request(
        uri: URI,
        range: String? = null,
        accept: String? = null,
        followRedirects: Boolean = true,
        receive: (HttpURLConnection) -> T,
    ): T {
        var target = uri
        repeat(6) {
            if (Thread.currentThread().isInterrupted) throw IOException("已取消")
            if (target.scheme != "https" || target.host == null || target.userInfo != null) {
                throw IOException("资料库返回了无效的文件链接")
            }
            val connection = target.toURL().openConnection() as HttpURLConnection
            try {
                connection.instanceFollowRedirects = false
                connection.connectTimeout = if (accept == null) 12_000 else 10_000
                connection.readTimeout = if (accept == null && range == null) 30_000 else 15_000
                connection.setRequestProperty("User-Agent", userAgent)
                connection.setRequestProperty("Accept-Encoding", "identity")
                if (accept != null) connection.setRequestProperty("Accept", accept)
                if (range != null) connection.setRequestProperty("Range", range)
                if (!followRedirects || connection.responseCode !in redirects) return receive(connection)
                val next = connection.getHeaderField("Location")
                    ?: throw IOException("资料库返回了无效的文件链接")
                target = target.resolve(next)
            } finally {
                connection.disconnect()
            }
        }
        throw IOException("文件链接跳转次数过多")
    }
}
