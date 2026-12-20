package com.v2ray.ang.handler

import android.content.Context
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
// VERIFY every import below: search each class name with "Go to file"
// and fix the package if it differs in your checkout.
import com.v2ray.ang.core.CoreConfigManager
import com.v2ray.ang.core.CoreNativeManager
import com.v2ray.ang.util.HttpUtil
import com.v2ray.ang.util.LogUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

/**
 * Imports the built-in subscription (BuildConfig.SUB_URL), tests every server
 * and selects the one with the lowest delay. Starting the service is left to the
 * existing connect flow, because it also handles the VPN permission dialog.
 */
object AutoConnectManager {
    private const val TAG = "AutoConnectManager"
    private const val MAX_PARALLEL_TESTS = 6

    /** Returns the GUID of the fastest server, or null when none responded. */
    suspend fun refreshAndSelectFastest(context: Context): String? =
        withContext(Dispatchers.IO) {
            importBuiltInSubscription()
            selectFastest(context)
        }

    private fun importBuiltInSubscription() {
        val url = BuildConfig.SUB_URL
        if (url.isBlank()) return
        try {
            // VERIFY: UrlContentRequest import and whether the headers callback is optional.
            val text = HttpUtil.getUrlContentWithUserAgent(
                UrlContentRequest(url = url, userAgent = "v2rayNG/1.0", timeout = 15000)
            )
            // VERIFY: signature, and that append = false replaces the old servers of this group.
            AngConfigManager.importBatchConfig(text, MmkvManager.DEFAULT_SUBSCRIPTION_ID, false)
        } catch (e: Exception) {
            // Never log the URL: it contains the subscription token.
            LogUtil.e(TAG, "built-in subscription import failed", e)
        }
    }

    private suspend fun selectFastest(context: Context): String? = coroutineScope {
        val gate = Semaphore(MAX_PARALLEL_TESTS)
        val results = MmkvManager.decodeAllServerList()
            .map { guid -> async { gate.withPermit { guid to measure(context, guid) } } }
            .awaitAll()

        val best = results.filter { it.second >= 0 }.minByOrNull { it.second }
            ?: return@coroutineScope null
        MmkvManager.setSelectServer(best.first)
        best.first
    }

    private fun measure(context: Context, guid: String): Long {
        return try {
            val cfg = CoreConfigManager.getV2rayConfig4Speedtest(context, guid)
            if (!cfg.status) return -1L
            val delay = CoreNativeManager.measureOutboundDelay(cfg.content, AppConfig.DELAY_TEST_URL)
            if (delay >= 0) MmkvManager.encodeServerTestDelayMillis(guid, delay)
            delay
        } catch (e: Exception) {
            LogUtil.e(TAG, "delay test failed for $guid", e)
            -1L
        }
    }
}

