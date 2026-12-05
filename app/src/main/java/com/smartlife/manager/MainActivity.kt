package com.smartlife.manager

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.PackageManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.webkit.JavascriptInterface
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.webkit.WebViewAssetLoader
import org.json.JSONObject

class MainActivity : AppCompatActivity() {
    private lateinit var web: WebView
    private var fileCb: ValueCallback<Array<Uri>>? = null
    private var pendingText: String? = null
    private val host = "appassets.androidplatform.net"

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        web = WebView(this)
        setContentView(web)
        val loader = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(this)).build()
        web.settings.apply {
            javaScriptEnabled = true; domStorageEnabled = true
            allowFileAccess = false; allowContentAccess = false
        }
        web.setBackgroundColor(0xFF07060A.toInt())
        web.addJavascriptInterface(Bridge(), "Android")
        web.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(v: WebView, r: WebResourceRequest): WebResourceResponse? =
                loader.shouldInterceptRequest(r.url)
            override fun shouldOverrideUrlLoading(v: WebView, r: WebResourceRequest): Boolean = r.url.host != host
            override fun onPageFinished(v: WebView, url: String) {
                v.evaluateJavascript("applyNative(" + JSONObject.quote(Reminders.takePending(this@MainActivity)) + ")", null)
                handleIntent(this@MainActivity.intent)
            }
        }
        web.webChromeClient = object : WebChromeClient() {
            override fun onShowFileChooser(w: WebView, cb: ValueCallback<Array<Uri>>, p: FileChooserParams): Boolean {
                fileCb?.onReceiveValue(null); fileCb = cb
                return try { startActivityForResult(p.createIntent(), 12); true } catch (e: Exception) { fileCb = null; false }
            }
        }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                web.evaluateJavascript("(window.backBtn?backBtn():false)") {
                    if (it != "true") { isEnabled = false; onBackPressedDispatcher.onBackPressed() }
                }
            }
        })
        web.loadUrl("https://$host/assets/index.html")
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); setIntent(intent); handleIntent(intent) }

    private fun handleIntent(i: Intent?) {
        val id = i?.getStringExtra("taskId") ?: return
        if (id.isEmpty()) return
        web.evaluateJavascript("openTask(" + JSONObject.quote(id) + ")", null)
        i.removeExtra("taskId")
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(rc: Int, res: Int, data: Intent?) {
        super.onActivityResult(rc, res, data)
        when (rc) {
            11 -> if (res == RESULT_OK) {
                val u = data?.getParcelableExtra<Uri>(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
                Reminders.setSound(this, u)
                web.evaluateJavascript("nativeSoundChanged()", null)
            }
            12 -> { fileCb?.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data)); fileCb = null }
            13 -> if (res == RESULT_OK && data?.data != null) {
                try {
                    contentResolver.openOutputStream(data.data!!)?.use { it.write((pendingText ?: "").toByteArray()) }
                    Toast.makeText(this, "تم حفظ النسخة الاحتياطية", Toast.LENGTH_SHORT).show()
                } catch (e: Exception) { Toast.makeText(this, "تعذر حفظ الملف", Toast.LENGTH_LONG).show() }
                pendingText = null
            }
        }
    }

    inner class Bridge {
        @JavascriptInterface fun sync(json: String) { try { Reminders.sync(this@MainActivity, json) } catch (e: Exception) { } }
        @JavascriptInterface fun soundName(): String = Reminders.soundName(this@MainActivity)
        @JavascriptInterface fun getVibrate(): Boolean = Reminders.vibrate(this@MainActivity)
        @JavascriptInterface fun setVibrate(v: Boolean) { Reminders.setVibrate(this@MainActivity, v) }
        @JavascriptInterface fun getSnooze(): Int = Reminders.snoozeMin(this@MainActivity)
        @JavascriptInterface fun setSnooze(m: Int) { Reminders.setSnooze(this@MainActivity, m) }
        @JavascriptInterface fun canExact(): Boolean = Reminders.canExact(this@MainActivity)
        @JavascriptInterface fun test() {
            Reminders.show(this@MainActivity, "test:" + System.currentTimeMillis(), "", "تذكير تجريبي")
        }
        @JavascriptInterface fun pickSound() {
            runOnUiThread {
                val i = Intent(RingtoneManager.ACTION_RINGTONE_PICKER)
                i.putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE,
                    RingtoneManager.TYPE_ALARM or RingtoneManager.TYPE_NOTIFICATION or RingtoneManager.TYPE_RINGTONE)
                i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                i.putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                i.putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "صوت التنبيه")
                i.putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, Reminders.soundUri(this@MainActivity))
                @Suppress("DEPRECATION") startActivityForResult(i, 11)
            }
        }
        @JavascriptInterface fun openAlarmSettings() {
            runOnUiThread {
                if (Build.VERSION.SDK_INT >= 31)
                    startActivity(Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:$packageName")))
            }
        }
        @JavascriptInterface fun saveFile(name: String, text: String) {
            runOnUiThread {
                pendingText = text
                val i = Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType("application/json").putExtra(Intent.EXTRA_TITLE, name)
                @Suppress("DEPRECATION") startActivityForResult(i, 13)
            }
        }
    }
}