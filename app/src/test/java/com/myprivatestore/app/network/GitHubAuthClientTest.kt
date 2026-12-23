package com.myprivatestore.app.network

import com.myprivatestore.app.model.TokenResponseDto
import kotlinx.coroutines.runBlocking
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class GitHubAuthClientTest {

    private lateinit var server: MockWebServer
    private lateinit var client: GitHubAuthClient

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        val base = server.url("/")
        client = GitHubAuthClient(HttpClients.createWebClient(HttpClients.createApiClient(base)), base)
    }

    @After
    fun tearDown() = server.shutdown()

    @Test
    fun `device code request sends only the public client id`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"device_code":"dc","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""))
        val code = client.requestDeviceCode("Iv1.public", "")
        assertEquals("ABCD-1234", code.userCode)
        val request = server.takeRequest()
        assertEquals("/login/device/code", request.path)
        assertEquals("application/json", request.getHeader("Accept"))
        assertNull(request.getHeader("Authorization"))
        val body = request.body.readUtf8()
        assertEquals("client_id=Iv1.public", body)
    }

    @Test
    fun `token polling posts the device grant`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"error":"authorization_pending"}"""))
        assertEquals(DevicePoll.Pending, client.pollToken("Iv1.public", "dc"))
        val body = server.takeRequest().body.readUtf8()
        assertTrue(body.contains("grant_type=urn%3Aietf%3Aparams%3Aoauth%3Agrant-type%3Adevice_code"))
        assertTrue(body.contains("device_code=dc"))
        assertTrue(!body.contains("client_secret"))
    }

    @Test
    fun `refresh does not need a client secret`() = runBlocking<Unit> {
        server.enqueue(MockResponse().setBody("""{"access_token":"ghu_new","expires_in":28800,"refresh_token":"ghr_new"}"""))
        val r = client.refresh("Iv1.public", "ghr_old")!!
        assertEquals("ghu_new", r.accessToken)
        assertTrue(!server.takeRequest().body.readUtf8().contains("client_secret"))
        server.enqueue(MockResponse().setBody("""{"error":"bad_refresh_token"}"""))
        assertNull(client.refresh("Iv1.public", "ghr_old"))
    }

    @Test
    fun `poll responses are interpreted`() {
        fun poll(error: String?, token: String? = null, interval: Int? = null) =
            GitHubAuthClient.interpretPoll(TokenResponseDto(accessToken = token, error = error, interval = interval))
        assertTrue(poll(null, "ghu_x") is DevicePoll.Authorized)
        assertEquals(DevicePoll.SlowDown(15), poll("slow_down", interval = 15))
        assertEquals(DevicePoll.Expired, poll("expired_token"))
        assertEquals(DevicePoll.Denied, poll("access_denied"))
        assertTrue(poll("device_flow_disabled") is DevicePoll.Failed)
        assertTrue(poll("something_else") is DevicePoll.Failed)
    }
}
