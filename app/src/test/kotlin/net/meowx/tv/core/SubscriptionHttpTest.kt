package net.meowx.tv.core

import org.json.JSONObject
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ServerSocket
import java.net.SocketException
import java.net.URI
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread

class SubscriptionHttpTest {
    private val server = ServerSocket().apply { bind(InetSocketAddress("127.0.0.1", 0)) }
    private val proxy = Proxy(Proxy.Type.HTTP, server.localSocketAddress)
    private val seen = ConcurrentLinkedQueue<String>()

    // 既能当 VPN 下的目标服务器，也能当本机代理，均不需要外网。
    private val worker = thread(isDaemon = true) {
        while (!server.isClosed) {
            val client = try { server.accept() } catch (e: SocketException) {
                if (server.isClosed) break else throw e
            }
            client.use {
                it.soTimeout = 3000
                val input = it.getInputStream().bufferedReader()
                val target = input.readLine().split(' ')[1]
                val headers = input.lineSequence().takeWhile(String::isNotEmpty)
                    .associate { line -> line.substringBefore(':').lowercase() to line.substringAfter(':').trim() }
                seen.add("$target ${headers["user-agent"]} ${headers["mmwx-refresh"]}")
                val response = when (URI(target).path) {
                    "/old" -> "302 Found\r\nLocation: /profile\r\n\r\n"
                    "/denied" -> "403 Forbidden\r\n\r\n"
                    "/loop" -> "307 Temporary Redirect\r\nLocation: /loop\r\n\r\n"
                    else -> "200 OK\r\nSubscription-Userinfo: upload=1; download=2\r\n\r\nproxies: []"
                }
                it.getOutputStream().write("HTTP/1.0 $response".toByteArray())
            }
        }
    }

    @After fun close() {
        server.close()
        worker.join(3000)
    }

    @Test fun idleAndExplicitDirectUseOnlyTheCore() {
        assertNull(subscriptionProxy(false, false, "rule"))
        assertNull(subscriptionProxy(false, true, "global"))
        assertNull(subscriptionProxy(true, true, "direct"))
        assertNull(subscriptionProxy(true, false, "direct"))
        val url = "http://127.0.0.1:${server.localPort}/profile"
        val result = fetchSubscription(url, "clash.meta", false, null) { u, ua, push ->
            assertEquals(url, u)
            assertEquals("clash.meta", ua)
            assertFalse(push)
            Reply("direct", JSONObject())
        }
        assertEquals("direct", result.text)
        assertTrue(seen.isEmpty())
    }

    @Test fun vpnUsesAppNetworkAndKeepsHeadersAcrossRedirect() {
        val route = subscriptionProxy(true, false, "rule")
        assertSame(Proxy.NO_PROXY, route)
        val result = fetchSubscription("http://127.0.0.1:${server.localPort}/old", "MeowX", true, route) { _, _, _ ->
            throw IOException("直连超时")
        }
        assertEquals(listOf("/old MeowX push", "/profile MeowX push"), seen.toList())
        assertEquals("proxies: []", result.text)
        assertEquals("upload=1; download=2", result.header("subscription-userinfo"))
    }

    @Test fun localProxyDoesNotRequireSystemProxyOrLocalDns() {
        val route = subscriptionProxy(true, true, "global")!!
        assertEquals(Proxy.Type.HTTP, route.type())
        assertEquals(InetSocketAddress("127.0.0.1", SystemProxy.PORT), route.address())
        val url = "http://panel.invalid/profile"
        val result = fetchSubscription(url, "clash.meta", false, proxy) { _, _, _ -> error("unexpected direct request") }
        assertEquals("proxies: []", result.text)
        assertEquals(listOf("$url clash.meta null"), seen.toList())
    }

    @Test fun unavailableProxyFallsBackOnceWithOriginalRequest() {
        server.close()
        val url = "http://panel.invalid/profile"
        var attempts = 0
        val result = fetchSubscription(url, "MeowX", true, proxy) { u, ua, push ->
            attempts++
            assertEquals(url, u)
            assertEquals("MeowX", ua)
            assertTrue(push)
            Reply("direct", JSONObject())
        }
        assertEquals(1, attempts)
        assertEquals("direct", result.text)
    }

    @Test fun httpAndRedirectErrorsDoNotRetryDirectly() {
        for ((path, message) in listOf("denied" to "HTTP 403", "loop" to "跳转次数过多")) {
            val failure = assertThrows(IOException::class.java) {
                fetchSubscription("http://panel.invalid/$path", "MeowX", false, proxy) { _, _, _ -> error("unexpected direct request") }
            }
            assertTrue(failure.message.orEmpty().contains(message))
        }
        assertEquals(7, seen.size)
    }

    @Test fun deviceHeadersNeverFollowAnUntrustedRedirect() {
        val source = "https://panel.invalid"
        var calls = 0
        val device = SubscriptionDevice({ source }, { "A".repeat(43) }) { uri, headers ->
            calls++
            assertEquals("panel.invalid", uri.host)
            assertEquals("android-tv", headers["X-MeowX-Device-Platform"])
            assertEquals("A".repeat(43), headers["X-MeowX-Device-Key"])
            SubscriptionDevice.Response(302, "https://other.invalid/x/sub")
        }
        val get = device.forSubscription("$source/x/sub", true)!!
        assertThrows(IOException::class.java) { get("MeowX") }
        assertEquals(1, calls)
    }
}
