package dev.renakoni.voicebox.core

import com.sun.net.httpserver.HttpServer
import java.net.InetSocketAddress
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadSourceSelectionTest {
    @Test fun normalizesAnOfficialReleaseToGitHubFirst() {
        val asset = "/download/v1.3.0/Voicebox-1.3.0-arm64.apk"
        val mirror = DownloadSources.cnbReleases + asset
        assertEquals(listOf(GitHubReleases.releasesUrl + asset, mirror), DownloadSources.candidates(listOf(mirror)))
    }

    @Test fun officialReleaseWaitsForAValidPrimary() {
        withProbeServer("application/zip") { urls ->
            assertEquals(0, preferredMirror(urls, 42, preferFirst = true) {})
        }
    }

    @Test fun officialReleaseFallsBackWhenPrimaryIsAnHtmlPage() {
        withProbeServer("text/html") { urls ->
            assertEquals(1, preferredMirror(urls, 42, preferFirst = true) {})
        }
    }

    private fun withProbeServer(primaryType: String, verify: (List<String>) -> Unit) {
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        val workers = Executors.newFixedThreadPool(2)
        val mirrorResponded = CountDownLatch(1)
        server.executor = workers
        server.createContext("/primary") { exchange ->
            exchange.use {
                if (mirrorResponded.await(2, TimeUnit.SECONDS)) {
                    it.responseHeaders.set("Content-Type", primaryType)
                    it.responseHeaders.set("Content-Length", "42")
                    it.sendResponseHeaders(200, -1)
                }
            }
        }
        server.createContext("/mirror") { exchange ->
            exchange.use {
                it.responseHeaders.set("Content-Type", "application/zip")
                it.responseHeaders.set("Content-Length", "42")
                it.sendResponseHeaders(200, -1)
            }
            mirrorResponded.countDown()
        }
        server.start()
        val origin = "http://127.0.0.1:${server.address.port}"
        try {
            verify(listOf("$origin/primary", "$origin/mirror"))
        } finally {
            server.stop(0)
            workers.shutdownNow()
        }
    }
}
