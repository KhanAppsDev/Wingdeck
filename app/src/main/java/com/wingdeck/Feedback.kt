package com.wingdeck

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.io.File

/**
 * Everything you tell WingDeck on the phone (ratings, tweaks, re-recorded angles) is appended
 * here as one JSON object per line. The PC window pulls it for "Copy report for Claude".
 */
object Feedback {
    private fun file(ctx: Context) = File(ctx.filesDir, "feedback.jsonl")

    fun log(ctx: Context, type: String, posture: Posture?, vararg data: Pair<String, Any?>) {
        val o = JSONObject()
        o.put("t", System.currentTimeMillis())
        o.put("type", type)
        if (posture != null) o.put("posture", posture.name)
        for ((k, v) in data) o.put(k, v ?: JSONObject.NULL)
        runCatching { file(ctx).appendText(o.toString() + "\n") }
        Log.i(PostureEngine.TAG, "WDCOACH $o")
    }

    fun all(ctx: Context): List<JSONObject> = runCatching {
        file(ctx).readLines().mapNotNull { runCatching { JSONObject(it) }.getOrNull() }
    }.getOrDefault(emptyList())
}
