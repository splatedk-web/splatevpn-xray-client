package com.igareck.antidpi;

import java.io.IOException;
import java.net.BindException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;

final class SplatePortCheck {
    private SplatePortCheck() {}

    static void requireFree(int port) throws IOException {
        if (port < 1024 || port > 65535) throw new IllegalArgumentException("Invalid SOCKS5 port");
        try (ServerSocket probe = new ServerSocket()) {
            probe.setReuseAddress(true);
            probe.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 1);
        } catch (BindException busy) {
            throw new IOException("Порт SOCKS5 занят (127.0.0.1:" + port +
                "). Повторите запуск для выбора свободного порта.", busy);
        }
    }
}
