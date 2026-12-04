package com.subhrodip.placementportal.document;

import org.junit.jupiter.api.Test;

import java.io.DataInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.ServerSocket;
import java.net.Socket;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class ClamAvVirusScannerTest {
    @Test
    void unavailableScannerNeverTreatsContentAsClean() {
        ClamAvVirusScanner scanner = new ClamAvVirusScanner("127.0.0.1", 1, 50);

        assertEquals(ScanResult.UNAVAILABLE, scanner.scan("synthetic".getBytes()));
    }

    @Test
    void cleanAndInfectedResponsesAreDistinguished() throws Exception {
        assertEquals(ScanResult.CLEAN, scanWithResponse("stream: OK\0"));
        assertEquals(ScanResult.INFECTED, scanWithResponse("stream: Eicar FOUND\0"));
        assertEquals(ScanResult.UNAVAILABLE, scanWithResponse("stream: UNKNOWN\0"));
        assertEquals(ScanResult.CLEAN, scanWithResponse("stream: OK\n"));
    }

    private static ScanResult scanWithResponse(String response) throws Exception {
        try (ServerSocket server = new ServerSocket(0)) {
            Thread responder = Thread.ofVirtual().start(() -> {
                try (Socket socket = server.accept()) {
                    DataInputStream input = new DataInputStream(socket.getInputStream());
                    input.readFully(new byte[10]);
                    int chunkSize;
                    while ((chunkSize = input.readInt()) != 0) {
                        input.skipNBytes(chunkSize);
                    }
                    OutputStream output = socket.getOutputStream();
                    output.write(response.getBytes());
                    output.flush();
                } catch (Exception exception) {
                    throw new IllegalStateException(exception);
                }
            });
            ScanResult result = new ClamAvVirusScanner("127.0.0.1", server.getLocalPort(), 1000)
                    .scan("synthetic".getBytes());
            responder.join();
            return result;
        }
    }
}
