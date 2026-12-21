package com.sendtotv.server.browser

import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.WebResourceResponse
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream

/**
 * Блокировщик рекламы для встроенного браузера: запросы к рекламным и следящим доменам
 * (≈130 тыс.: StevenBlack/hosts, EasyList, RU AdList, фильтры uBlock Origin — только доменные
 * правила) не уходят в сеть, плюс скрытие типовых рекламных блоков. Списки обновляются
 * автоматически раз в неделю и вручную из настроек.
 */
object AdBlock {
    @Volatile private var domains: HashSet<String>? = null
    @Volatile private var loading = false

    /** Источники — те же фильтр-списки, что у uBlock Origin / Adblock Plus (берём доменные правила). */
    private val SOURCES = listOf(
        "https://raw.githubusercontent.com/StevenBlack/hosts/master/hosts",
        "https://easylist.to/easylist/easylist.txt",
        "https://raw.githubusercontent.com/dimisa-RUAdList/RUAdListCDN/main/lists/ruadlist.ubo.min.txt",
        "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/filters.txt",
        "https://raw.githubusercontent.com/uBlockOrigin/uAssets/master/filters/badware.txt"
    )
    private val EXTRA = listOf("an.yandex.ru", "yabs.yandex.ru", "adfox.ru", "ads.adfox.ru", "banners.adfox.ru", "ad.mail.ru",
        "r.mradx.net", "top-fwz1.mail.ru", "adriver.ru", "mc.yandex.ru", "tns-counter.ru", "marketgid.com", "mgid.com",
        "smi2.ru", "24smi.org", "buzzoola.com", "relap.io")
    /** Никогда не блокируем целиком — иначе ломаются основные сайты. */
    private val KEEP = setOf("yandex.ru", "ya.ru", "vk.com", "vk.ru", "mail.ru", "youtube.com", "google.com", "googlevideo.com",
        "ytimg.com", "rutube.ru", "vkvideo.ru", "kinopoisk.ru", "twitch.tv", "wikipedia.org", "yandex.net", "userapi.com", "vkuser.net")
    private const val WEEK_MS = 7L * 24 * 3600 * 1000

    private fun updatedFile(context: Context) = java.io.File(context.filesDir, "adblock/hosts.txt.gz")

    val count: Int get() = domains?.size ?: 0

    /** Загрузка списка в фоне (~0,5 с, ~8 МБ памяти): скачанный при обновлении, иначе встроенный. */
    fun preload(context: Context, force: Boolean = false) {
        if ((domains != null && !force) || loading) return
        loading = true
        val app = context.applicationContext
        Thread {
            try {
                val f = updatedFile(app)
                val input = if (f.exists() && f.length() > 1000) f.inputStream() else app.assets.open("adblock/hosts.txt.gz")
                val set = HashSet<String>(140_000)
                GZIPInputStream(input).bufferedReader().useLines { lines ->
                    lines.forEach { if (it.isNotBlank()) set.add(it) }
                }
                domains = set
            } catch (e: Exception) { } finally { loading = false }
        }.apply { priority = Thread.MIN_PRIORITY }.start()
        autoUpdateIfDue(app)
    }

    /** Автообновление раз в неделю (если включено в настройках). */
    fun autoUpdateIfDue(context: Context) {
        if (!com.sendtotv.server.Prefs.adblockAutoUpdate) return
        if (System.currentTimeMillis() - com.sendtotv.server.Prefs.adblockUpdatedAt < WEEK_MS) return
        update(context) { _, _ -> }
    }

    @Volatile private var updating = false

    /**
     * Скачивает свежие списки, оставляет доменные правила (hosts и «||domain^»), сохраняет
     * и сразу подменяет действующий список. [done] вызывается в фоновом потоке: (успех, доменов).
     */
    fun update(context: Context, done: (Boolean, Int) -> Unit) {
        if (updating) { done(false, count); return }
        updating = true
        val app = context.applicationContext
        Thread {
            var ok = false
            var n = count
            try {
                val set = HashSet<String>(140_000)
                val rule = Regex("^\\|\\|([a-z0-9][a-z0-9.-]*\\.[a-z]{2,})\\^(\\$(third-party|3p|all|doc|important)(,[a-z0-9-]+)*)?$")
                var sourcesOk = 0
                for (src in SOURCES) {
                    try {
                        val c = java.net.URL(src).openConnection() as java.net.HttpURLConnection
                        c.connectTimeout = 15000; c.readTimeout = 30000
                        if (c.responseCode != 200) continue
                        c.inputStream.bufferedReader().useLines { lines ->
                            lines.forEach { raw ->
                                val l = raw.trim().lowercase()
                                if (l.startsWith("0.0.0.0 ")) {
                                    val d = l.substringAfter(' ').substringBefore(' ').substringBefore('#').trim()
                                    if (d.contains('.') && d != "0.0.0.0") set.add(d)
                                } else if (l.startsWith("||")) {
                                    rule.find(l)?.let { set.add(it.groupValues[1]) }
                                }
                            }
                        }
                        c.disconnect()
                        sourcesOk++
                    } catch (e: Exception) { }
                }
                if (sourcesOk < SOURCES.size) domains?.let { set.addAll(it) }  // не теряем домены из-за сбоя одного источника
                if (sourcesOk > 0 && set.size > 10_000) {
                    set.addAll(EXTRA)
                    set.removeAll(KEEP)
                    val f = updatedFile(app)
                    f.parentFile?.mkdirs()
                    val tmp = java.io.File(f.parentFile, "hosts.tmp")
                    java.util.zip.GZIPOutputStream(tmp.outputStream()).bufferedWriter().use { w ->
                        set.forEach { w.write(it); w.write("\n") }
                    }
                    tmp.renameTo(f)
                    domains = set
                    n = set.size
                    com.sendtotv.server.Prefs.adblockUpdatedAt = System.currentTimeMillis()
                    ok = true
                }
            } catch (e: Exception) { } finally { updating = false }
            done(ok, n)
        }.apply { priority = Thread.MIN_PRIORITY }.start()
    }

    /** Блокировать ли запрос: проверяем хост и все его родительские домены. */
    fun shouldBlock(url: Uri): Boolean {
        val set = domains ?: return false
        var host = url.host?.lowercase() ?: return false
        while (true) {
            if (set.contains(host)) return true
            val dot = host.indexOf('.')
            if (dot < 0 || host.indexOf('.', dot + 1) < 0) return false  // дошли до домена второго уровня
            host = host.substring(dot + 1)
        }
    }

    fun emptyResponse() = WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))

    /** Скрытие типовых рекламных контейнеров (то, что пришло с «чистых» доменов). */
    const val COSMETIC_JS = "(function(){if(document.getElementById('stv-ab'))return;" +
        "var s=document.createElement('style');s.id='stv-ab';s.textContent=" +
        "'ins.adsbygoogle,.adsbygoogle,[id^=\"google_ads\"],[id^=\"div-gpt-ad\"],iframe[src*=\"doubleclick\"],' +" +
        "'iframe[src*=\"googlesyndication\"],[data-ad-slot],[id*=\"yandex_rtb\"],[id^=\"adfox\"],.adfox,' +" +
        "'[class*=\"advert-banner\"],[class^=\"ad-banner\"],[aria-label=\"Реклама\"],[aria-label=\"Advertisement\"]' +" +
        "'{display:none!important}';(document.head||document.documentElement).appendChild(s);})()"

    /** Очистка всех данных браузера: кэш, cookies (выход из аккаунтов), localStorage, формы. */
    fun clearBrowserData(context: Context, done: () -> Unit) {
        WebView(context).apply { clearCache(true); clearHistory(); clearFormData(); destroy() }
        WebStorage.getInstance().deleteAllData()
        @Suppress("DEPRECATION") WebViewDatabase.getInstance(context).clearHttpAuthUsernamePassword()
        CookieManager.getInstance().removeAllCookies { CookieManager.getInstance().flush(); done() }
    }
}
