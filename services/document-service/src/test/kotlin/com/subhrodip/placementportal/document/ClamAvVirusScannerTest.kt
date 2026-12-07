package com.subhrodip.placementportal.document

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.io.DataInputStream
import java.net.ServerSocket

internal class ClamAvVirusScannerTest {
    @Test
    fun unavailableScannerNeverTreatsContentAsClean() {
        val scanner = ClamAvVirusScanner("127.0.0.1", 1, 50)

        assertEquals(ScanResult.UNAVAILABLE, scanner.scan("synthetic".toByteArray()))
    }

    @Test
    fun cleanAndInfectedResponsesAreDistinguished() {
        assertEquals(ScanResult.CLEAN, scanWithResponse("stream: OK\u0000"))
        assertEquals(ScanResult.INFECTED, scanWithResponse("stream: Eicar FOUND\u0000"))
        assertEquals(ScanResult.UNAVAILABLE, scanWithResponse("stream: UNKNOWN\u0000"))
        assertEquals(ScanResult.CLEAN, scanWithResponse("stream: OK\n"))
    }

    private fun scanWithResponse(response: String): ScanResult {
        ServerSocket(0).use { server ->
            val responder = Thread.ofVirtual().start {
                try {
                    server.accept().use { socket ->
                        val input = DataInputStream(socket.getInputStream())
                        input.readFully(ByteArray(10))
                        while (true) {
                            val chunkSize = input.readInt()
                            if (chunkSize == 0) break
                            input.skipNBytes(chunkSize.toLong())
                        }
                        val output = socket.getOutputStream()
                        output.write(response.toByteArray())
                        output.flush()
                    }
                } catch (exception: Exception) {
                    throw IllegalStateException(exception)
                }
            }
            val result = ClamAvVirusScanner("127.0.0.1", server.localPort, 1000)
                .scan("synthetic".toByteArray())
            responder.join()
            return result
        }
    }
}
