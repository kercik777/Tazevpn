package tkm.vitamin.vpn.ui

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import tkm.vitamin.vpn.ui.MobileSheetDialog as BottomSheetDialog

/** The captcha remains on its real HTTPS address in a bottom sheet. */
class MobileCaptchaController(private val host: FragmentActivity): AutoCloseable {
    private var dialog: BottomSheetDialog?=null
    private var currentId: String?=null
    private var cleanupWeb: (() -> Unit)?=null
    private var showOnResume=false
    private val receiver=object: BroadcastReceiver() {
        override fun onReceive(context: Context,intent: Intent) {
            val id=intent.getStringExtra("id") ?: return
            if(intent.action==host.packageName+".CAPTCHA_CLOSE") {
                if(currentId==id) { val sheet=dialog;currentId=null;cleanupWeb?.invoke();sheet?.dismiss() }
            } else {
                // Only the visible activity owns the WebView; other hosts replay on resume.
                if(!host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) return
                if(currentId==id) {
                    if(showOnResume && host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) dialog?.show()
                    return
                }
                val url=intent.getStringExtra("url") ?: return
                val client=intent.getStringExtra("client") ?: "openflux"
                if(!CaptchaAddressPolicy.allowedOpenFlux(url)) { reply(id,"error:invalid captcha address");return }
                when(client) {
                    "openfluxkey" -> showOpenfluxKeyIfKnown(id,url)
                    tkm.vitamin.vpn.group.YandexCaptchaRequests.CLIENT -> showSubscriptionCheck(id,url)
                    else -> showOpenFlux(id,url)
                }
            }
        }
    }
    private val lifecycleObserver=androidx.lifecycle.LifecycleEventObserver { _,event ->
        if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME) host.lifecycleScope.launch {
            val pending=withContext(Dispatchers.IO) { tkm.vitamin.vpn.bg.carrier.CarrierUiRequests.pending() }
            if(pending!=null && host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                receiver.onReceive(host,pending)
        }
    }
    init {
        val filter=IntentFilter(host.packageName+".CAPTCHA_REQUEST").apply { addAction(host.packageName+".CAPTCHA_CLOSE") }
        ContextCompat.registerReceiver(host,receiver,filter,host.packageName+".SERVICE",null,ContextCompat.RECEIVER_NOT_EXPORTED)
        host.lifecycle.addObserver(lifecycleObserver)
    }
    private fun reply(id: String,result: String) {
        host.sendBroadcast(Intent(host.packageName+".CAPTCHA_RESULT").setPackage(host.packageName).putExtra("id",id).putExtra("result",result),host.packageName+".SERVICE")
    }
    /** Kept apart by name: the two sheets differ in what they read from the page, and both are long. */
    private fun showOpenfluxKeyIfKnown(id: String,url: String) = showOpenFluxKey(id,url)

    /**
     * The subscription's check: the translator's page in the sheet, the checkbox on it clicked for the user where the
     * page allows, and the cookies of the session sent back the moment `spravka` is there - or when the user, seeing a
     * page without a check, presses "Готово". The update that waits for these cookies is in the service's own process
     * and asks Yandex again as soon as they arrive.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun showSubscriptionCheck(id: String,url: String) {
        if(tkm.vitamin.vpn.bg.carrier.CarrierUiRequests.pending()?.getStringExtra("id")!=id) return
        val previousSheet=dialog
        cleanupWeb?.invoke()
        previousSheet?.dismiss()
        currentId=id
        showOnResume=true
        val ui=ServerUi(host)
        val sheet=BottomSheetDialog(host)
        dialog=sheet
        val body=LinearLayout(host).apply { orientation=LinearLayout.VERTICAL;setBackgroundColor(MobilePalette.solid) }
        body.addView(TextView(host).apply {
            text="Проверка Яндекса";textSize=19f;setTextColor(MobilePalette.text);setPadding(ui.dp(16),ui.dp(14),ui.dp(16),ui.dp(4))
        })
        body.addView(TextView(host).apply {
            text="Яндекс просит подтвердить, что запросы делает человек. Пройдите проверку и нажмите «Готово»: обновление подписки продолжится само."
            textSize=13f;setTextColor(MobilePalette.muted);setPadding(ui.dp(16),0,ui.dp(16),ui.dp(10))
        })
        var cleaned=false
        var cookies=""
        val web=WebView(host).apply {
            setBackgroundColor(MobilePalette.solid)
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.loadWithOverviewMode=true
            settings.useWideViewPort=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString=tkm.vitamin.vpn.group.YandexTranslate.USER_AGENT
            webChromeClient=android.webkit.WebChromeClient()
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this,true)
            webViewClient=object: WebViewClient() {
                // Only Yandex's own pages hold the check; nothing else opens here.
                override fun shouldOverrideUrlLoading(view: WebView,request: WebResourceRequest)=
                    !CaptchaAddressPolicy.allowedOpenFlux(request.url.toString())
            }
        }
        body.addView(web,LinearLayout.LayoutParams(-1,(host.resources.displayMetrics.heightPixels*.6f).toInt()))
        fun readCookies(): String {
            val manager=android.webkit.CookieManager.getInstance()
            val merged=linkedMapOf<String,String>()
            for(address in (listOfNotNull(url,web.url)+SUB_CHECK_HOSTS)
                .filter(CaptchaAddressPolicy::allowedOpenFlux).distinct())
                manager.getCookie(address).orEmpty().split(';').map { it.trim() }.filter { '=' in it }
                    .forEach { merged[it.substringBefore('=')]=it.substringAfter('=') }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
        fun submit() {
            if(currentId!=id) return
            val header=readCookies()
            if(header.isEmpty() || header.length>16384 || header.any { it=='\n' || it=='\r' }) {
                return
            }
            reply(id,header);currentId=null;cleanupWeb?.invoke();sheet.dismiss()
        }
        val buttons=LinearLayout(host).apply { setPadding(ui.dp(16),ui.dp(10),ui.dp(16),ui.dp(16)) }
        buttons.addView(ui.button("Позже") { sheet.dismiss() },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=ui.dp(8) })
        buttons.addView(ui.button("Готово, проверка пройдена",primary=true) { submit() },LinearLayout.LayoutParams(0,-2,2f))
        body.addView(buttons)
        val polling=object: Runnable {
            override fun run() {
                if(currentId!=id || cleaned) return
                cookies=readCookies()
                // The mark of a passed check, and nothing else, sends the answer by itself; a page without one
                // waits for the user's "Готово".
                if("spravka=" in cookies) { submit();return }
                web.postDelayed(this,500)
            }
        }
        val expiry=android.os.Handler(android.os.Looper.getMainLooper())
        val expire=Runnable { if(currentId==id) { reply(id,"error:timeout");currentId=null;cleanupWeb?.invoke();sheet.dismiss() } }
        val cleanup: () -> Unit = {
            if(!cleaned) {
                cleaned=true
                expiry.removeCallbacks(expire)
                web.removeCallbacks(polling)
                if(currentId==id) { reply(id,"error:cancelled");currentId=null }
                web.stopLoading();web.destroy()
                if(dialog===sheet) dialog=null
                cleanupWeb=null
            }
        }
        cleanupWeb=cleanup
        sheet.setOnDismissListener { cleanup() }
        sheet.setCancelable(false)
        sheet.setContentView(body)
        expiry.postDelayed(expire,tkm.vitamin.vpn.bg.carrier.NativeCaptchaPolicy.visibleTimeout(tkm.vitamin.vpn.group.YandexCaptchaRequests.CLIENT))
        if(host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) sheet.show()
        web.onResume()
        web.loadUrl(url)
        web.postDelayed(polling,500)
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun showOpenFlux(id: String,url: String) {
        if(tkm.vitamin.vpn.bg.carrier.CarrierUiRequests.pending()?.getStringExtra("id")!=id) return
        val previousSheet=dialog
        cleanupWeb?.invoke()
        previousSheet?.dismiss()
        currentId=id
        showOnResume=true
        val ui=ServerUi(host)
        val sheet=BottomSheetDialog(host)
        dialog=sheet
        val body=LinearLayout(host).apply { orientation=LinearLayout.VERTICAL;setBackgroundColor(MobilePalette.solid) }
        body.addView(TextView(host).apply { text="Яндекс просит пройти проверку";textSize=19f;setTextColor(MobilePalette.text);setPadding(ui.dp(16),ui.dp(14),ui.dp(16),ui.dp(4)) })
        body.addView(TextView(host).apply {
            text="Пройдите проверку, затем нажмите «Готово». Если страница откроется без проверки, OpenFlux передаст результат сам."
            textSize=13f;setTextColor(MobilePalette.muted);setPadding(ui.dp(16),0,ui.dp(16),ui.dp(10))
        })
        var cleaned=false
        var settledSince=0L
        val web=WebView(host).apply {
            setBackgroundColor(MobilePalette.solid)
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.loadWithOverviewMode=true
            settings.useWideViewPort=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            webChromeClient=android.webkit.WebChromeClient()
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this,true)
            webViewClient=object: WebViewClient() {
                // The check may pass through Yandex's own pages; nothing else opens here.
                override fun shouldOverrideUrlLoading(view: WebView,request: WebResourceRequest)=
                    !CaptchaAddressPolicy.allowedOpenFlux(request.url.toString())
            }
        }
        body.addView(web,LinearLayout.LayoutParams(-1,(host.resources.displayMetrics.heightPixels*.6f).toInt()))
        fun cookies(): String {
            val manager=android.webkit.CookieManager.getInstance()
            val merged=linkedMapOf<String,String>()
            for(address in listOfNotNull(url,web.url).filter(CaptchaAddressPolicy::allowedOpenFlux).distinct())
                manager.getCookie(address).orEmpty().split(';').map { it.trim() }.filter { '=' in it }
                    .forEach { merged[it.substringBefore('=')]=it.substringAfter('=') }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
        fun submit() {
            if(currentId!=id) return
            val header=cookies()
            if(header.isEmpty() || header.length>16384 || header.any { it=='\n' || it=='\r' }) {
                android.widget.Toast.makeText(host,"Проверка ещё не пройдена",android.widget.Toast.LENGTH_SHORT).show()
                return
            }
            reply(id,header);currentId=null;cleanupWeb?.invoke();sheet.dismiss()
        }
        val buttons=LinearLayout(host).apply { setPadding(ui.dp(16),ui.dp(10),ui.dp(16),ui.dp(16)) }
        buttons.addView(ui.button("Позже") { sheet.dismiss() },LinearLayout.LayoutParams(0,-2,1f).apply { marginEnd=ui.dp(8) })
        buttons.addView(ui.button("Готово, проверка пройдена",primary=true) { submit() },LinearLayout.LayoutParams(0,-2,2f))
        body.addView(buttons)
        val polling=object: Runnable {
            override fun run() {
                if(currentId!=id || cleaned) return
                val address=web.url.orEmpty()
                val settled=web.progress==100 && CaptchaAddressPolicy.allowedOpenFlux(address) && !CaptchaAddressPolicy.openFluxCheckpoint(address)
                val now=android.os.SystemClock.uptimeMillis()
                if(!settled) settledSince=0L
                else if(settledSince==0L) settledSince=now
                else if(now-settledSince>=1_500L && cookies().isNotEmpty()) { submit();return }
                web.postDelayed(this,300)
            }
        }
        val expiry=android.os.Handler(android.os.Looper.getMainLooper())
        val expire=Runnable { if(currentId==id) { reply(id,"error:timeout");currentId=null;cleanupWeb?.invoke();sheet.dismiss() } }
        val cleanup: () -> Unit = {
            if(!cleaned) {
                cleaned=true
                expiry.removeCallbacks(expire)
                web.removeCallbacks(polling)
                // "Позже" or the sheet's own dismissal declines; the client stays quiet for a while.
                if(currentId==id) { reply(id,"error:cancelled");currentId=null }
                web.stopLoading();web.destroy()
                if(dialog===sheet) dialog=null
                cleanupWeb=null
            }
        }
        cleanupWeb=cleanup
        sheet.setOnDismissListener { cleanup() }
        sheet.setCancelable(false)
        sheet.setContentView(body)
        expiry.postDelayed(expire,tkm.vitamin.vpn.bg.carrier.NativeCaptchaPolicy.visibleTimeout("openflux"))
        if(host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) sheet.show()
        web.onResume()
        web.loadUrl(url)
        web.postDelayed(polling,300)
    }
    /**
     * The wlruscfd/openflux-server fork's check, as its app shows it (CaptchaWebViewDialog): a desktop Chrome page with
     * a "checking in the background" note, cookie banners accepted on their own, and the result sent by itself once the
     * Yandex document itself has loaded (no "captcha" in the path, readyState complete, #client-config present), with
     * the cookies of every Yandex host the app reads. "Продолжить" sends them again; closing declines for now.
     */
    @SuppressLint("SetJavaScriptEnabled")
    private fun showOpenFluxKey(id: String,url: String) {
        if(tkm.vitamin.vpn.bg.carrier.CarrierUiRequests.pending()?.getStringExtra("id")!=id) return
        val previousSheet=dialog
        cleanupWeb?.invoke()
        previousSheet?.dismiss()
        currentId=id
        showOnResume=true
        val ui=ServerUi(host)
        val sheet=BottomSheetDialog(host)
        dialog=sheet
        val body=LinearLayout(host).apply { orientation=LinearLayout.VERTICAL;setBackgroundColor(MobilePalette.solid) }
        val header=LinearLayout(host).apply { gravity=android.view.Gravity.CENTER_VERTICAL }
        header.addView(TextView(host).apply { text="Решите проверку, чтобы продолжить";textSize=19f;setTextColor(MobilePalette.text);setPadding(ui.dp(16),ui.dp(14),ui.dp(8),ui.dp(10)) },LinearLayout.LayoutParams(0,-2,1f))
        header.addView(android.widget.ImageButton(host).apply {
            setImageResource(tkm.vitamin.vpn.R.drawable.ic_navigation_close)
            imageTintList=android.content.res.ColorStateList.valueOf(MobilePalette.accent(host))
            background=null;contentDescription="Закрыть проверку"
            setOnClickListener { sheet.dismiss() }
        },LinearLayout.LayoutParams(ui.dp(48),ui.dp(48)))
        body.addView(header)
        val hint=LinearLayout(host).apply { gravity=android.view.Gravity.CENTER_VERTICAL;setPadding(ui.dp(16),0,ui.dp(16),ui.dp(10)) }
        hint.addView(android.widget.ProgressBar(host).apply { indeterminateTintList=android.content.res.ColorStateList.valueOf(MobilePalette.muted) },LinearLayout.LayoutParams(ui.dp(18),ui.dp(18)))
        hint.addView(TextView(host).apply {
            text="Яндекс проверяет вас в фоне. Ничего делать не нужно: окно закроется само, пустая страница здесь это нормально."
            textSize=13f;setTextColor(MobilePalette.muted);setPadding(ui.dp(12),0,0,0)
        },LinearLayout.LayoutParams(0,-2,1f))
        body.addView(hint)
        var cleaned=false
        var solved=false
        val web=WebView(host).apply {
            setBackgroundColor(MobilePalette.solid)
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.loadsImagesAutomatically=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            settings.mixedContentMode=android.webkit.WebSettings.MIXED_CONTENT_NEVER_ALLOW
            settings.userAgentString=FORK_USER_AGENT
            webChromeClient=android.webkit.WebChromeClient()
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            android.webkit.CookieManager.getInstance().setAcceptThirdPartyCookies(this,true)
            webViewClient=object: WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView,request: WebResourceRequest)=
                    !CaptchaAddressPolicy.allowedOpenFlux(request.url.toString())
            }
        }
        body.addView(web,LinearLayout.LayoutParams(-1,(host.resources.displayMetrics.heightPixels*.7f).toInt()))
        fun cookies(): String {
            val manager=android.webkit.CookieManager.getInstance()
            val merged=linkedMapOf<String,String>()
            for(address in (listOfNotNull(url,web.url)+FORK_COOKIE_HOSTS).filter(CaptchaAddressPolicy::allowedOpenFlux).distinct())
                manager.getCookie(address).orEmpty().split(';').map { it.trim() }.filter { '=' in it }
                    .forEach { merged[it.substringBefore('=')]=it.substringAfter('=') }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }
        fun submit() {
            if(currentId!=id || !solved) return
            val header=cookies()
            if(header.isEmpty() || header.length>16384 || header.any { it=='\n' || it=='\r' }) return
            reply(id,header);currentId=null;cleanupWeb?.invoke();sheet.dismiss()
        }
        body.addView(ui.button("Продолжить") { submit() },LinearLayout.LayoutParams(-1,-2).apply { setMargins(ui.dp(16),ui.dp(10),ui.dp(16),ui.dp(16)) })
        val polling=object: Runnable {
            override fun run() {
                if(currentId!=id || cleaned) return
                web.evaluateJavascript(FORK_ACCEPT_CONSENT,null)
                web.evaluateJavascript(FORK_READY) { raw ->
                    if(raw=="true" && currentId==id && !cleaned) { solved=true;submit() }
                }
                web.postDelayed(this,700)
            }
        }
        val expiry=android.os.Handler(android.os.Looper.getMainLooper())
        val expire=Runnable { if(currentId==id) { reply(id,"error:timeout");currentId=null;cleanupWeb?.invoke();sheet.dismiss() } }
        val cleanup: () -> Unit = {
            if(!cleaned) {
                cleaned=true
                expiry.removeCallbacks(expire)
                web.removeCallbacks(polling)
                if(currentId==id) { reply(id,"error:cancelled");currentId=null }
                web.stopLoading();web.destroy()
                if(dialog===sheet) dialog=null
                cleanupWeb=null
            }
        }
        cleanupWeb=cleanup
        sheet.setOnDismissListener { cleanup() }
        sheet.setCancelable(false)
        sheet.setContentView(body)
        expiry.postDelayed(expire,tkm.vitamin.vpn.bg.carrier.NativeCaptchaPolicy.visibleTimeout("openfluxkey"))
        if(host.lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)) sheet.show()
        web.onResume()
        web.loadUrl(url)
        web.postDelayed(polling,700)
    }
    override fun close() {
        val sheet = dialog
        // A recreated activity can show the pending request again.
        currentId = null
        cleanupWeb?.invoke()
        sheet?.dismiss()
        host.lifecycle.removeObserver(lifecycleObserver)
        runCatching { host.unregisterReceiver(receiver) }
    }
    private companion object {
        // The hosts the check leaves its session on: spravka itself lives on .yandex.ru, the rest are its own pages.
        val SUB_CHECK_HOSTS=listOf("https://translate.yandex.ru","https://yandex.ru","https://yandex.com",
            "https://captcha.yandex.ru","https://smartcaptcha.yandexcloud.net")
        // openflux-app's CaptchaWebViewDialog: its browser, the hosts it reads cookies from, its consent and ready checks.
        const val FORK_USER_AGENT="Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        val FORK_COOKIE_HOSTS=listOf("https://yandex.com/","https://yandex.ru/","https://passport.yandex.ru/","https://auth.yandex.ru/",
            "https://disk.yandex.ru/","https://docs.yandex.ru/")
        const val FORK_ACCEPT_CONSENT="""(function () {
          var wanted = ['Allow all', 'Разрешить все', 'Accept all', 'Allow essential cookies', 'Разрешить обязательные'];
          var nodes = document.querySelectorAll('button, [role=button], a');
          for (var i = 0; i < nodes.length; i++) {
            var t = (nodes[i].innerText || nodes[i].textContent || '').trim();
            for (var j = 0; j < wanted.length; j++) { if (t === wanted[j]) { nodes[i].click(); return 'clicked'; } }
          }
          return 'none';
        })();"""
        const val FORK_READY="""(function () {
          if (location.pathname.toLowerCase().indexOf('captcha') !== -1) return false;
          return document.readyState === 'complete' && !!document.getElementById('client-config');
        })();"""
    }
}
