package com.pocketorca.bot.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** vc56 三端点契约：迁移/镜像/编辑/切槽（含空槽创建）与越界钳制。 */
class EndpointsTest {

    @Test
    fun legacySingleEndpointMigratesOnce() {
        val s = Settings(baseUrl = "http://a:8080/v1", apiKey = "k1").migrateEndpoints()
        assertEquals(1, s.endpoints.size)
        assertEquals("http://a:8080/v1", s.endpoints[0].baseUrl)
        assertEquals("k1", s.endpoints[0].apiKey)
        // 幂等：再迁不变
        assertEquals(1, s.migrateEndpoints().endpoints.size)
    }

    @Test
    fun editActiveMirrorsBaseUrlAndKey() {
        val s = Settings(baseUrl = "http://a:1/v1").migrateEndpoints()
        val e = s.editActive(baseUrl = "http://b:2/v1", apiKey = "k2")
        assertEquals("http://b:2/v1", e.baseUrl)
        assertEquals("k2", e.apiKey)
        assertEquals("http://b:2/v1", e.endpoints[0].baseUrl)
        // 槽 0 未被污染
        assertEquals("http://a:1/v1", s.endpoints[0].baseUrl)
    }

    @Test
    fun switchCreatesEmptySlotsAndClamps() {
        val s = Settings(baseUrl = "http://a:1/v1").migrateEndpoints()
        val s3 = s.switchEndpoint(2)
        assertEquals(3, s3.endpoints.size)
        assertEquals(2, s3.activeEndpoint)
        assertEquals("", s3.baseUrl)
        // 越界钳制
        assertEquals(2, s3.switchEndpoint(9).activeEndpoint)
    }

    @Test
    fun switchBackRestoresMirror() {
        val s = Settings(baseUrl = "http://a:1/v1", apiKey = "ka").migrateEndpoints()
            .editActive(baseUrl = "http://a:1/v1", apiKey = "ka2")
        val s2 = s.switchEndpoint(1).editActive(baseUrl = "http://b:2/v1", apiKey = "kb")
        assertEquals("http://b:2/v1", s2.baseUrl)
        val back = s2.switchEndpoint(0)
        assertEquals("http://a:1/v1", back.baseUrl)
        assertEquals("ka2", back.apiKey)
    }

    @Test
    fun emptySettingsStaysEmptyUntilEdit() {
        val s = Settings().migrateEndpoints()
        assertTrue(s.endpoints.isEmpty())
        val e = s.editActive(baseUrl = "http://c:3/v1")
        assertEquals(1, e.endpoints.size)
        assertEquals("http://c:3/v1", e.baseUrl)
    }
}
