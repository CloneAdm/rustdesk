package com.carriez.flutter_hbb

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.text.InputFilter
import android.text.InputType
import android.text.method.PasswordTransformationMethod
import android.util.Base64
import android.widget.EditText
import android.widget.LinearLayout
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

internal class W2SettingsLock(private val activity: Activity) {
    private val prefs = activity.getSharedPreferences(KEY_SHARED_PREFERENCES, Context.MODE_PRIVATE)
    val enabled: Boolean get() = prefs.contains("w2_settings_pin_hash")

    private fun encode(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)
    private fun decode(value: String): ByteArray = Base64.decode(value, Base64.NO_WRAP)

    private fun hash(pin: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(pin.toCharArray(), salt, 120_000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    private fun input(label: Int): EditText = EditText(activity).apply {
        setHint(label)
        inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_VARIATION_PASSWORD
        filters = arrayOf(InputFilter.LengthFilter(12))
        setSingleLine(true)
        transformationMethod = PasswordTransformationMethod.getInstance()
        importantForAutofill = android.view.View.IMPORTANT_FOR_AUTOFILL_NO
    }

    fun unlock(result: (Boolean) -> Unit) {
        if (!enabled) {
            result(true)
            return
        }
        val pin = input(R.string.w2_settings_pin)
        val dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.w2_settings_unlock)
            .setView(pin)
            .setPositiveButton(android.R.string.ok, null)
            .setNegativeButton(android.R.string.cancel) { _, _ -> result(false) }
            .setOnCancelListener { result(false) }
            .create()
        dialog.setOnShowListener {
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val now = System.currentTimeMillis()
                if (now < prefs.getLong("w2_settings_pin_retry", 0L)) {
                    pin.error = activity.getString(R.string.w2_settings_pin_wait)
                    return@setOnClickListener
                }
                val salt = prefs.getString("w2_settings_pin_salt", "").orEmpty()
                val expected = prefs.getString("w2_settings_pin_hash", "").orEmpty()
                val valid = try {
                    salt.isNotEmpty() && expected.isNotEmpty() &&
                        MessageDigest.isEqual(hash(pin.text.toString(), decode(salt)), decode(expected))
                } catch (_: IllegalArgumentException) {
                    false
                }
                if (valid) {
                    prefs.edit().remove("w2_settings_pin_retry").apply()
                    dialog.dismiss()
                    result(true)
                } else {
                    prefs.edit().putLong("w2_settings_pin_retry", now + 5000).apply()
                    pin.text.clear()
                    pin.error = activity.getString(R.string.w2_settings_pin_invalid)
                }
            }
        }
        dialog.show()
    }

    fun change(result: (Boolean) -> Unit) {
        unlock { authorized ->
            if (!authorized) {
                result(false)
                return@unlock
            }
            val pin = input(R.string.w2_settings_pin)
            val confirm = input(R.string.w2_settings_pin_confirm)
            val fields = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 0, 32, 0)
                addView(pin)
                addView(confirm)
            }
            val builder = AlertDialog.Builder(activity)
                .setTitle(R.string.w2_settings_pin_title)
                .setView(fields)
                .setPositiveButton(android.R.string.ok, null)
                .setNegativeButton(android.R.string.cancel) { _, _ -> result(false) }
                .setOnCancelListener { result(false) }
            if (enabled) {
                builder.setNeutralButton(R.string.w2_settings_pin_remove) { _, _ ->
                    prefs.edit().remove("w2_settings_pin_salt")
                        .remove("w2_settings_pin_hash").remove("w2_settings_pin_retry").apply()
                    result(true)
                }
            }
            val dialog = builder.create()
            dialog.setOnShowListener {
                dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                    val value = pin.text.toString()
                    if (!value.matches(Regex("[0-9]{6,12}"))) {
                        pin.error = activity.getString(R.string.w2_settings_pin_length)
                    } else if (value != confirm.text.toString()) {
                        confirm.error = activity.getString(R.string.w2_settings_pin_mismatch)
                    } else {
                        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
                        prefs.edit().putString("w2_settings_pin_salt", encode(salt))
                            .putString("w2_settings_pin_hash", encode(hash(value, salt)))
                            .remove("w2_settings_pin_retry").apply()
                        dialog.dismiss()
                        result(true)
                    }
                }
            }
            dialog.show()
        }
    }
}
