package com.screenai.assistant.security

import android.content.Context
import android.util.Base64
import com.screenai.assistant.Prefs

/**
 * The lock-screen PIN (used only for unattended scheduled runs) and the learned keypad positions.
 * The PIN is encrypted with the Android Keystore (AES-256-GCM, see [Vault]) before it is written, never logged, and can be forgotten at any time.
 */
object PinStore {
    private const val KEY_PIN = "lock_pin_enc"
    private const val KEY_PAD = "lock_pad_layout"

    fun hasPin(ctx: Context): Boolean = Prefs.getText(ctx, KEY_PIN, "").isNotEmpty()

    fun savePin(ctx: Context, pin: String): Boolean {
        // a numeric PIN (4-8 digits) or an alphanumeric password (4-32 characters); both are stored the same encrypted way
        if (pin.length !in 4..32 || pin.any { it.isISOControl() }) return false
        return try {
            Prefs.putText(ctx, KEY_PIN, Base64.encodeToString(Vault.encryptString(pin), Base64.NO_WRAP))
            true
        } catch (t: Throwable) {
            false
        }
    }

    fun loadPin(ctx: Context): String? {
        val raw = Prefs.getText(ctx, KEY_PIN, "")
        if (raw.isEmpty()) return null
        return try {
            Vault.decryptString(Base64.decode(raw, Base64.NO_WRAP))
        } catch (t: Throwable) {
            null
        }
    }

    /** True when the saved credential is digits only (keypad taps); false means an alphanumeric password (typed into the field). */
    fun isNumeric(secret: String): Boolean = secret.isNotEmpty() && secret.all { it in '0'..'9' }

    fun clear(ctx: Context) {
        Prefs.putText(ctx, KEY_PIN, "")
        Prefs.putText(ctx, KEY_PAD, "")
    }

    /** Key positions as fractions of the screen (0..1), for "0".."9" and "enter". */
    fun savePad(ctx: Context, pad: Map<String, Pair<Float, Float>>) {
        Prefs.putText(ctx, KEY_PAD, pad.entries.joinToString(";") { "${it.key}=${it.value.first},${it.value.second}" })
    }

    fun loadPad(ctx: Context): Map<String, Pair<Float, Float>> {
        val raw = Prefs.getText(ctx, KEY_PAD, "")
        if (raw.isEmpty()) return emptyMap()
        val out = HashMap<String, Pair<Float, Float>>()
        for (part in raw.split(';')) {
            val kv = part.split('=')
            if (kv.size != 2) continue
            val xy = kv[1].split(',')
            val x = xy.getOrNull(0)?.toFloatOrNull() ?: continue
            val y = xy.getOrNull(1)?.toFloatOrNull() ?: continue
            out[kv[0]] = x to y
        }
        return out
    }
}
