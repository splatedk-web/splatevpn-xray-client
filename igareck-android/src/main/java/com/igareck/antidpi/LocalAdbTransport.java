package com.igareck.antidpi;

import java.io.IOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.SocketTimeoutException;
import java.util.List;

/** Retry only TCP setup. A connected client may already be asking the user for permission. */
final class LocalAdbTransport {
    interface Dial<T> {
        T open(String host) throws IOException;
    }

    static <T> T connect(List<String> localAddresses, Dial<T> dial) throws IOException, InterruptedException {
        for (int round = 0; round < 2; round++) {
            if (round != 0) Thread.sleep(600);
            for (String host : localAddresses) {
                if (Thread.interrupted()) throw new InterruptedException();
                try {
                    return dial.open(host);
                } catch (IOException error) {
                    // libadb wraps the underlying socket exception in IOException.
                    Throwable cause = error.getCause() == null ? error : error.getCause();
                    if (!(cause instanceof ConnectException || cause instanceof NoRouteToHostException ||
                            cause instanceof SocketTimeoutException)) throw error;
                }
            }
        }
        throw new IOException("Локальный порт ADB недоступен. Проверьте отладку по сети на ТВ. " +
                "На некоторых моделях достаточно включить отладку по USB.");
    }

    private LocalAdbTransport() {}
}
