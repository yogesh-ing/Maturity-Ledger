package com.afec.app.debug

import android.content.Context
import com.afec.app.data.AfecRepository
import com.afec.app.domain.SmsIngestPolicy
import java.io.File

/**
 * Debug-only helper: feeds the bundled 90-day corpus (pushed to the app's private
 * files dir as corpus.tsv) through the same ingest pipeline the onboarding scan
 * uses, so the Expenses tab can be exercised on an emulator whose Telephony inbox
 * is empty. Does nothing in release builds (BuildConfig.DEBUG guard at the call site)
 * and does nothing when the file is absent.
 */
object CorpusSeeder {
    suspend fun seedIfPresent(context: Context): Int {
        val file = File(context.filesDir, "corpus.tsv")
        if (!file.exists()) return 0
        val repo = AfecRepository(context)
        var count = 0
        file.useLines { lines ->
            for (line in lines) {
                if (line.isBlank()) continue
                val parts = line.split('\t')
                if (parts.size < 3) continue
                val epoch = parts[0].toLongOrNull() ?: continue
                val sender = unescape(parts[1])
                val body = unescape(parts[2])
                if (!SmsIngestPolicy.shouldIngest(sender, body, epoch)) continue
                repo.ingestSms(sender, body, epoch)
                count++
            }
        }
        return count
    }

    private fun unescape(s: String): String = s
        .replace("\\n", "\n")
        .replace("\\t", "\t")
        .replace("\\\\", "\\")
}
