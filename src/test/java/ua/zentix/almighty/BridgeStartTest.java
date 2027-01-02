package ua.zentix.almighty;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.ServerSocket;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** A second server of one machine: the next free port, unless the owner named the port. */
class BridgeStartTest {
    private static ServerSocket open(int port) throws IOException {
        return new ServerSocket(port, 1, InetAddress.getLoopbackAddress());
    }

    @Test
    void aTakenPortGivesWayOnlyWhereNobodyNamedIt() throws IOException {
        try (ServerSocket first = open(0)) {
            int taken = first.getLocalPort();
            try (ServerSocket next = BridgeStart.open(taken, taken, BridgeStartTest::open)) {
                org.junit.jupiter.api.Assertions.assertTrue(next.getLocalPort() > taken, "the next free one");
            }
            assertThrows(BindException.class, () -> BridgeStart.open(taken, taken + 1, BridgeStartTest::open), "set by hand");
        }
        try (ServerSocket free = open(0)) {
            int port = free.getLocalPort();
            free.close();
            try (ServerSocket it = BridgeStart.open(port, port, BridgeStartTest::open)) {
                assertEquals(port, it.getLocalPort());
            }
        }
    }
}
