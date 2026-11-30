package com.srf.engine

import com.srf.engine.update.GrayUpdateProtocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GrayUpdateProtocolTest {

    @Test
    fun cohortBucketMatchesServerProtocolBitForBit() {
        // 基准值直接取自 downloadcenter/protocol.py 的 cohort_bucket('smartscale-ime', client_id)
        assertEquals(98, GrayUpdateProtocol.computeCohortBucket("smartscale-ime", "test-uuid-001"))
        assertEquals(33, GrayUpdateProtocol.computeCohortBucket("smartscale-ime", "android-client-alpha"))
        assertEquals(72, GrayUpdateProtocol.computeCohortBucket("smartscale-ime", "00000000-0000-0000-0000-000000000001"))
    }

    @Test
    fun rolloutEligibilityAndSemVerComparison() {
        assertFalse(GrayUpdateProtocol.isRolloutEligible(0, 0))
        assertTrue(GrayUpdateProtocol.isRolloutEligible(10, 0))
        assertTrue(GrayUpdateProtocol.isRolloutEligible(10, 9))
        assertFalse(GrayUpdateProtocol.isRolloutEligible(10, 10))
        assertTrue(GrayUpdateProtocol.isRolloutEligible(100, 99))

        assertTrue(GrayUpdateProtocol.compareVersions("1.1.0", "1.0.0") > 0)
        assertTrue(GrayUpdateProtocol.compareVersions("1.2.0", "1.1.9") > 0)
        assertTrue(GrayUpdateProtocol.compareVersions("1.1.0fix1", "1.1.0") > 0)
        assertEquals(0, GrayUpdateProtocol.compareVersions("v1.1.0", "1.1.0"))
        assertTrue(GrayUpdateProtocol.compareVersions("1.0.0", "1.1.0") < 0)
    }

    @Test
    fun parseCheckResponseAndBuildChannelDownloadUrl() {
        val sampleJson = """
            {
              "app": "smartscale-ime",
              "platform": "android",
              "channel": "stable",
              "latest_version": "1.1.0",
              "sequence": 1,
              "rollout_percent": 10,
              "bucket": 5,
              "eligible": true,
              "has_update": true,
              "notes": "接入匿名灰度更新与 SHA-256 校验安装",
              "published_at": "2026-11-30T14:00:00Z",
              "total_size": 7450123,
              "files_count": 1,
              "installer_path": "/v1/installer/smartscale-ime/android/latest"
            }
        """.trimIndent()

        val res = GrayUpdateProtocol.parseCheckResponse(sampleJson, fallbackBucket = 5)
        assertNotNull(res)
        assertEquals("1.1.0", res!!.latestVersion)
        assertEquals(10, res.rolloutPercent)
        assertEquals(5, res.bucket)
        assertTrue(res.eligible)
        assertTrue(res.hasUpdate)
        assertEquals(7450123L, res.totalSizeBytes)
        assertTrue(res.notes.contains("SHA-256"))

        val checkUrl = GrayUpdateProtocol.buildCheckUrl(currentVersion = "1.0.0", cohort = 5)
        assertEquals(
            "https://www.clblog.online/dl/v1/check/smartscale-ime/android/stable?current_version=1.0.0&cohort=5",
            checkUrl
        )

        val apkUrl = GrayUpdateProtocol.buildChannelApkDownloadUrl(version = "1.1.0", channel = "stable")
        assertEquals(
            "https://www.clblog.online/dl/v1/installer/smartscale-ime/android/1.1.0?channel=stable",
            apkUrl
        )
    }
}
