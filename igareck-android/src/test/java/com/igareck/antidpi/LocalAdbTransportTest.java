package com.igareck.antidpi;

import org.junit.Test;
import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class LocalAdbTransportTest {
    private final List<String> addresses = List.of("loopback", "own-interface");
    private final List<String> attempts = new ArrayList<>();

    @Test public void triesOwnAddressAfterWrappedSocketTimeout() throws Exception {
        String result = LocalAdbTransport.connect(addresses, host -> {
            attempts.add(host);
            if (host.equals("loopback")) throw new IOException(new SocketTimeoutException());
            return host;
        });
        assertEquals("own-interface", result);
        assertEquals(addresses, attempts);
    }

    @Test public void retriesRefusedConnectionsOnce() {
        assertThrows(IOException.class, () -> LocalAdbTransport.connect(addresses, host -> {
            attempts.add(host);
            throw new IOException(new ConnectException());
        }));
        assertEquals(List.of("loopback", "own-interface", "loopback", "own-interface"), attempts);
    }

    @Test public void doesNotRetryPermissionFailure() {
        IOException denied = new IOException("permission denied");
        assertSame(denied, assertThrows(IOException.class, () -> LocalAdbTransport.connect(addresses, host -> {
            attempts.add(host);
            throw denied;
        })));
        assertEquals(List.of("loopback"), attempts);
    }

    @Test public void cancellationPreventsSecondAttempt() {
        assertThrows(InterruptedException.class, () -> LocalAdbTransport.connect(addresses, host -> {
            attempts.add(host);
            Thread.currentThread().interrupt();
            throw new ConnectException();
        }));
        assertEquals(List.of("loopback"), attempts);
    }
}
