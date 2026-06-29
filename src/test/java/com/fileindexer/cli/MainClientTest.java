package com.fileindexer.cli;

import org.junit.jupiter.api.Test;

import java.net.ConnectException;

import static org.junit.jupiter.api.Assertions.assertThrows;

class MainClientTest {

    @Test
    void sendRequestToClosedPortFailsWithConnectException() {
        // Port 1 is privileged and not listening; connecting must fail fast,
        // which is what the CLI turns into a friendly "is the daemon running?" message.
        assertThrows(ConnectException.class,
                () -> Main.sendRequest("localhost", 1, "{\"action\":\"ping\"}"));
    }
}
