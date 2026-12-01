package com.ariel.subtitles

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.SharedPreferences
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {

    companion object {
        private const val REQ_PERMS = 10
        private const val REQ_PROJECTION = 11
    }

    private lateinit var prefs: SharedPreferences
    private lateinit var keyInput: EditText
    private lateinit var modelInput: EditText
    private lateinit var rpmInput: EditText
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = getSharedPreferences(Prefs.NAME, MODE_PRIVATE)
        if (prefs.getString(Prefs.MODEL, "") == Prefs.OLD_MODEL) {
            prefs.edit().putString(Prefs.MODEL, Prefs.DEFAULT_MODEL).apply()
        }
        val pad = (16 * resources.displayMetrics.density).toInt()

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            layoutDirection = View.LAYOUT_DIRECTION_RTL
        }

        fun label(t: String, size: Float = 15f) = TextView(this).apply {
            text = t
            textSize = size
            textDirection = View.TEXT_DIRECTION_RTL
            setPadding(0, pad / 2, 0, pad / 4)
        }

        root.addView(label("כתוביות חיות", 24f).apply { setTypeface(typeface, Typeface.BOLD) })
        root.addView(label("כתוביות בעברית לכל סרטון שמתנגן בטלפון, בחלון צף מעל כל האפליקציות."))

        root.addView(label("מפתח API של Gemini:"))
        keyInput = EditText(this).apply {
            setText(prefs.getString(Prefs.KEY, ""))
            hint = "AQ... או AIza..."
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            textDirection = View.TEXT_DIRECTION_LTR
        }
        root.addView(keyInput)
        root.addView(Button(this).apply {
            text = "קבל מפתח חינמי (Google AI Studio)"
            isAllCaps = false
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://aistudio.google.com/apikey")))
            }
        })

        root.addView(label("מודל (אפשר להשאיר כמו שהוא):"))
        modelInput = EditText(this).apply {
            setText(prefs.getString(Prefs.MODEL, Prefs.DEFAULT_MODEL))
            textDirection = View.TEXT_DIRECTION_LTR
            inputType = InputType.TYPE_CLASS_TEXT
        }
        root.addView(modelInput)

        root.addView(label("מקסימום בקשות לדקה (במפתח חינמי: 5):"))
        rpmInput = EditText(this).apply {
            setText(prefs.getInt(Prefs.RPM, Prefs.DEFAULT_RPM).toString())
            inputType = InputType.TYPE_CLASS_NUMBER
            textDirection = View.TEXT_DIRECTION_LTR
        }
        root.addView(rpmInput)
        root.addView(label("כל קטע סאונד יהיה באורך של 60 חלקי המספר הזה, בשניות. 5 בקשות = קטע של 12 שניות.", 12f))

        root.addView(Button(this).apply {
            text = "1. אשר הצגה מעל אפליקציות אחרות"
            isAllCaps = false
            setOnClickListener {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
                )
            }
        })
        root.addView(Button(this).apply {
            text = "2. הפעל כתוביות"
            isAllCaps = false
            textSize = 18f
            setOnClickListener { onStartClicked() }
        })
        root.addView(Button(this).apply {
            text = "עצור"
            isAllCaps = false
            setOnClickListener {
                startService(Intent(this@MainActivity, CaptionService::class.java).setAction(CaptionService.ACTION_STOP))
            }
        })

        status = label("")
        root.addView(status)
        root.addView(label(
            "טיפים:\n" +
                "• בחלון האישור של אנדרואיד בחר \"מסך מלא\" (Entire screen) ולא אפליקציה אחת.\n" +
                "• אפשר לגרור את חלון הכתוביות לכל מקום. ✕ סוגר אותו.\n" +
                "• אפליקציות מוגנות (כמו נטפליקס) חוסמות הקלטת סאונד, ושם לא יופיעו כתוביות.\n" +
                "• הכתוביות מופיעות בעיכוב של כמה שניות.",
            13f
        ))

        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refreshStatus()
    }

    override fun onPause() {
        super.onPause()
        saveSettings()
    }

    private fun saveSettings() {
        prefs.edit()
            .putString(Prefs.KEY, keyInput.text.toString().trim())
            .putString(Prefs.MODEL, modelInput.text.toString().trim().ifEmpty { Prefs.DEFAULT_MODEL })
            .putInt(Prefs.RPM, rpmInput.text.toString().trim().toIntOrNull()?.coerceIn(1, 60) ?: Prefs.DEFAULT_RPM)
            .apply()
    }

    private fun refreshStatus() {
        val overlay = if (Settings.canDrawOverlays(this)) "✓" else "✗"
        val mic = if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) "✓" else "✗"
        val run = if (CaptionService.running) "פועל" else "כבוי"
        status.text = "הצגה מעל אפליקציות: $overlay   |   הקלטת סאונד: $mic   |   מצב: $run"
    }

    private fun onStartClicked() {
        saveSettings()
        if (keyInput.text.isBlank()) {
            toast("צריך להדביק קודם מפתח Gemini")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            toast("צריך קודם לאשר הצגה מעל אפליקציות (כפתור 1)")
            return
        }
        val needed = mutableListOf<String>()
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed += Manifest.permission.RECORD_AUDIO
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed += Manifest.permission.POST_NOTIFICATIONS
        }
        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMS)
            return
        }
        requestProjection()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQ_PERMS) return
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            requestProjection()
        } else {
            toast("בלי הרשאת הקלטה אי אפשר לשמוע את הסרטון")
        }
        refreshStatus()
    }

    private fun requestProjection() {
        val mpm = getSystemService(MediaProjectionManager::class.java)
        @Suppress("DEPRECATION")
        startActivityForResult(mpm.createScreenCaptureIntent(), REQ_PROJECTION)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode != REQ_PROJECTION) return
        if (resultCode != RESULT_OK || data == null) {
            toast("ההקלטה לא אושרה")
            return
        }
        val svc = Intent(this, CaptionService::class.java)
            .putExtra(CaptionService.EXTRA_CODE, resultCode)
            .putExtra(CaptionService.EXTRA_DATA, data)
        startForegroundService(svc)
        toast("הכתוביות פועלות. פתח את הסרטון.")
        moveTaskToBack(true)
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
}
