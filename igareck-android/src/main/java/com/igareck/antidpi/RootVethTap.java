package com.igareck.antidpi;

import android.annotation.SuppressLint;
import android.content.Context;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.os.Process;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.system.StructPollfd;

import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.Closeable;
import java.io.File;
import java.io.FileDescriptor;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.net.NetworkInterface;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Root (UID 0) L2 TAP session for `libnfqws2.so` on Android 8.0+ (API 26+) and Android TV
 * (including wired Ethernet `eth0`).
 *
 * Primary transport (API 26+): Linux `veth` pair (`spltap0 <-> spltap1`) + `AF_PACKET` `SOCK_RAW`
 * bridged over an `AF_UNIX` `SOCK_SEQPACKET` pair to `libnfqws2.so`, filtering kernel TX echoes.
 * Fallback transport (API 29+): `TestNetworkManager.createTapInterface()` with manual root NAT
 * (no `EthernetManager`, no `TetheringManager`, never touches `eth0`).
 */
final class RootVethTap implements Closeable {
    static final String HOST_IFACE = "spltap0";
    static final String PEER_IFACE = "spltap1";
    static final String GATEWAY_IP = "10.213.77.1";
    static final String CLIENT_IP = "10.213.77.2";
    static final String SUBNET_CIDR = "10.213.77.1/30";
    static final String CLIENT_CIDR = "10.213.77.2/32";
    static final String CLIENT_MAC_STR = "02:11:22:33:44:55";
    static final int MTU = 1400;

    static final String CHAIN_FWD = "SPLATE_ADPI_FWD";
    static final String CHAIN_NAT = "SPLATE_ADPI_NAT";
    static final String CHAIN_LO_GUARD = "SPLATE_ADPI_LO";
    static final int RULE_PREF_RETURN = 9499;
    static final int RULE_PREF_EGRESS = 9500;

    private static final byte[] CLIENT_IPV4 = {10, (byte) 213, 77, 2};
    private static final byte[] GATEWAY_IPV4 = {10, (byte) 213, 77, 1};
    private static final byte[] DNS_IPV4 = {1, 1, 1, 1};
    private static final byte[] CLIENT_MAC = {0x02, 0x11, 0x22, 0x33, 0x44, 0x55};

    private static final Pattern ROUTE_TABLE_PATTERN =
        Pattern.compile("\\bdev\\s+([^\\s]+)(?:.*\\btable\\s+([^\\s]+))?");
    private static final Pattern RULE_LOOKUP_PATTERN =
        Pattern.compile("lookup\\s+([^\\s]+)");

    private final Context context;
    private final AtomicBoolean closed = new AtomicBoolean(false);
    private volatile boolean open = false;
    private volatile String activeHostIface = HOST_IFACE;
    private volatile String transportMode = "none";
    private volatile String activeUplinkTable = "";
    private volatile String activeUplinkIface = "";
    private volatile String previousIpForward = null;
    private byte[] gatewayMac;

    // veth + AF_PACKET bridge resources
    private FileDescriptor afPacketFd;
    private FileDescriptor bridgeLocalFd;
    private FileDescriptor bridgeRemoteFd;
    private FileDescriptor wakeupReadFd;
    private FileDescriptor wakeupWriteFd;
    private Thread txThread;
    private Thread rxThread;

    // Fallback TestNetworkManager TAP resource (API 29+)
    private ParcelFileDescriptor testTapPfd;

    RootVethTap(Context context) {
        this.context = context;
    }

    void open(String preferredUplinkIface) throws Exception {
        if (Process.myUid() != 0) {
            throw new IOException("Root TAP requires UID 0 (su)");
        }
        closed.set(false);
        cleanupStaleStatic();

        Exception vethError = null;
        try {
            openVethBridge();
            transportMode = "root_veth_af_packet";
        } catch (Exception error) {
            vethError = error;
            closeHandlesQuietly();
            if (Build.VERSION.SDK_INT >= 29) {
                try {
                    openTestTapDirect();
                    transportMode = "root_test_tap";
                } catch (Exception tapError) {
                    closeHandlesQuietly();
                    tapError.addSuppressed(vethError);
                    throw new IOException(
                        "Не удалось поднять Root TAP (veth: " + vethError.getMessage() +
                            "; testtap: " + tapError.getMessage() + ")",
                        tapError
                    );
                }
            } else {
                throw new IOException("Не удалось создать veth/AF_PACKET под root: " + vethError.getMessage(), vethError);
            }
        }

        try {
            applyInterfaceAndNat(activeHostIface, preferredUplinkIface);
            open = true;
        } catch (Exception error) {
            close();
            throw error;
        }
    }

    boolean isReusable() {
        if (!open || closed.get()) return false;
        FileDescriptor fd = descriptor();
        if (fd == null || !fd.valid()) return false;
        if ("root_veth_af_packet".equals(transportMode)) {
            if (afPacketFd == null || !afPacketFd.valid()
                    || bridgeLocalFd == null || !bridgeLocalFd.valid()
                    || txThread == null || !txThread.isAlive()
                    || rxThread == null || !rxThread.isAlive()) {
                return false;
            }
        }
        return new File("/sys/class/net/" + activeHostIface).exists();
    }

    FileDescriptor descriptor() {
        if (testTapPfd != null) return testTapPfd.getFileDescriptor();
        return bridgeRemoteFd;
    }

    byte[] configuration() {
        byte[] b = new byte[34];
        byte[] magic = {'I', 'G', 'T', 'A', 'P', '4', 0, 1};
        System.arraycopy(magic, 0, b, 0, 8);
        System.arraycopy(CLIENT_IPV4, 0, b, 8, 4);
        System.arraycopy(GATEWAY_IPV4, 0, b, 12, 4);
        System.arraycopy(DNS_IPV4, 0, b, 16, 4);
        System.arraycopy(CLIENT_MAC, 0, b, 20, 6);
        System.arraycopy(gatewayMac, 0, b, 26, 6);
        b[32] = (byte) ((MTU >>> 8) & 0xFF);
        b[33] = (byte) (MTU & 0xFF);
        return b;
    }

    synchronized void refreshUplink(String preferredUplinkIface) throws Exception {
        if (!open || closed.get()) return;
        UplinkRoute uplink = resolveUplinkTable(preferredUplinkIface);
        if (uplink == null) return;
        if (uplink.table.equals(activeUplinkTable) && uplink.iface.equals(activeUplinkIface)) {
            return;
        }
        replaceEgressRule(activeHostIface, uplink.table);
        activeUplinkTable = uplink.table;
        activeUplinkIface = uplink.iface;
    }

    JSONObject statusJson() {
        JSONObject obj = new JSONObject();
        try {
            obj.put("transport", transportMode);
            obj.put("iface", activeHostIface);
            obj.put("uplink_table", activeUplinkTable);
            obj.put("uplink_iface", activeUplinkIface);
            obj.put("open", open && !closed.get());
            obj.put("cleanup_ok", closed.get());
        } catch (Exception ignored) {
        }
        return obj;
    }

    @Override
    public synchronized void close() {
        closed.set(true);
        open = false;
        closeHandlesQuietly();
        cleanupStaleStatic();
        if ("0".equals(previousIpForward)) {
            writeSysctl("/proc/sys/net/ipv4/ip_forward", "0");
            previousIpForward = null;
        }
    }

    private void openVethBridge() throws Exception {
        String ipBatch = "link add " + HOST_IFACE + " type veth peer name " + PEER_IFACE + "\n"
            + "link set " + HOST_IFACE + " mtu " + MTU + " up\n"
            + "link set " + PEER_IFACE + " mtu " + MTU + " up\n"
            + "addr replace " + SUBNET_CIDR + " dev " + HOST_IFACE + "\n";
        if (!execIpBatch(ipBatch)) {
            execChecked("ip", "link", "add", HOST_IFACE, "type", "veth", "peer", "name", PEER_IFACE);
            execChecked("ip", "link", "set", HOST_IFACE, "mtu", Integer.toString(MTU), "up");
            execChecked("ip", "link", "set", PEER_IFACE, "mtu", Integer.toString(MTU), "up");
            execChecked("ip", "addr", "replace", SUBNET_CIDR, "dev", HOST_IFACE);
        }
        execBestEffort("ip", "link", "set", PEER_IFACE, "promisc", "on");

        activeHostIface = HOST_IFACE;
        gatewayMac = readInterfaceMac(HOST_IFACE);

        int peerIfIndex = Os.if_nametoindex(PEER_IFACE);
        if (peerIfIndex <= 0) {
            NetworkInterface ni = NetworkInterface.getByName(PEER_IFACE);
            if (ni != null) peerIfIndex = ni.getIndex();
        }
        if (peerIfIndex <= 0) {
            throw new IOException("Cannot resolve interface index for " + PEER_IFACE);
        }

        // protocol=0 on socket() avoids capturing traffic from unrelated interfaces before bind().
        afPacketFd = Os.socket(OsConstants.AF_PACKET, OsConstants.SOCK_RAW, 0);
        SocketAddress packetAddr = buildPacketSocketAddress(OsConstants.ETH_P_ALL, peerIfIndex);
        Os.bind(afPacketFd, packetAddr);

        bridgeLocalFd = new FileDescriptor();
        bridgeRemoteFd = new FileDescriptor();
        Os.socketpair(OsConstants.AF_UNIX, OsConstants.SOCK_SEQPACKET, 0, bridgeLocalFd, bridgeRemoteFd);

        FileDescriptor[] wakeupPipe = Os.pipe();
        wakeupReadFd = wakeupPipe[0];
        wakeupWriteFd = wakeupPipe[1];

        // Increase socket buffers so bursts do not drop frames in the userspace bridge.
        runCatchingIntOpt(afPacketFd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, 1024 * 1024);
        runCatchingIntOpt(afPacketFd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, 1024 * 1024);
        runCatchingIntOpt(bridgeLocalFd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, 1024 * 1024);
        runCatchingIntOpt(bridgeLocalFd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, 1024 * 1024);
        runCatchingIntOpt(bridgeRemoteFd, OsConstants.SOL_SOCKET, OsConstants.SO_RCVBUF, 1024 * 1024);
        runCatchingIntOpt(bridgeRemoteFd, OsConstants.SOL_SOCKET, OsConstants.SO_SNDBUF, 1024 * 1024);

        final FileDescriptor pkt = afPacketFd;
        final FileDescriptor local = bridgeLocalFd;
        final FileDescriptor wake = wakeupReadFd;

        txThread = new Thread(() -> pumpTx(local, pkt, wake), "root-veth-tx");
        txThread.setDaemon(true);
        txThread.start();

        rxThread = new Thread(() -> pumpRx(pkt, local, wake), "root-veth-rx");
        rxThread.setDaemon(true);
        rxThread.start();
    }

    @SuppressLint("PrivateApi")
    private void openTestTapDirect() throws Exception {
        Object tnm = context.getSystemService("test_network");
        if (tnm == null) {
            throw new IOException("test_network service unavailable");
        }
        Object tap = tnm.getClass().getMethod("createTapInterface").invoke(tnm);
        String name = (String) tap.getClass().getMethod("getInterfaceName").invoke(tap);
        ParcelFileDescriptor pfd = (ParcelFileDescriptor) tap.getClass().getMethod("getFileDescriptor").invoke(tap);
        if (name == null || name.isEmpty() || pfd == null || !pfd.getFileDescriptor().valid()) {
            throw new IOException("Invalid TestNetworkManager TAP interface");
        }
        testTapPfd = pfd;
        activeHostIface = name;
        execChecked("ip", "link", "set", name, "mtu", Integer.toString(MTU), "up");
        execChecked("ip", "addr", "replace", SUBNET_CIDR, "dev", name);
        gatewayMac = readInterfaceMac(name);
    }

    private void applyInterfaceAndNat(String iface, String preferredUplinkIface) throws Exception {
        if (previousIpForward == null) {
            previousIpForward = readSysctl("/proc/sys/net/ipv4/ip_forward");
        }
        writeSysctl("/proc/sys/net/ipv4/ip_forward", "1");
        writeSysctl("/proc/sys/net/ipv4/conf/" + iface + "/rp_filter", "0");
        writeSysctl("/proc/sys/net/ipv4/conf/" + iface + "/accept_local", "1");
        execBestEffort("ip", "neigh", "replace", CLIENT_IP, "lladdr", CLIENT_MAC_STR, "dev", iface, "nud", "permanent");

        // Batch isolated filter + nat chains in a single iptables-restore --noflush call;
        // fall back to individual iptables invocations if iptables-restore is unavailable.
        String restoreScript = buildIptablesRestoreScript(iface);
        if (!execIptablesRestore(restoreScript)) {
            execIptables("-N", CHAIN_FWD);
            execIptables("-F", CHAIN_FWD);
            execIptables("-A", CHAIN_FWD, "-i", iface, "-s", CLIENT_CIDR, "-j", "ACCEPT");
            execIptables("-A", CHAIN_FWD, "-o", iface, "-d", CLIENT_CIDR, "-m", "conntrack", "--ctstate", "ESTABLISHED,RELATED", "-j", "ACCEPT");

            execIptables("-t", "nat", "-N", CHAIN_NAT);
            execIptables("-t", "nat", "-F", CHAIN_NAT);
            execIptables("-t", "nat", "-A", CHAIN_NAT, "-s", CLIENT_CIDR, "!", "-o", iface, "-j", "MASQUERADE");
        }
        while (execIptablesQuiet("-D", "FORWARD", "-j", CHAIN_FWD)) { /* deduplicate */ }
        execIptablesChecked("-I", "FORWARD", "1", "-j", CHAIN_FWD);
        while (execIptablesQuiet("-t", "nat", "-D", "POSTROUTING", "-j", CHAIN_NAT)) { /* deduplicate */ }
        execIptablesChecked("-t", "nat", "-I", "POSTROUTING", "1", "-j", CHAIN_NAT);

        // Policy routing rules: return path to spltap0 + egress path to physical uplink (bypassing VPN tun0)
        deleteRulesByPref(RULE_PREF_RETURN);
        execChecked("ip", "rule", "add", "pref", Integer.toString(RULE_PREF_RETURN), "to", CLIENT_CIDR, "lookup", "main");

        UplinkRoute uplink = resolveUplinkTable(preferredUplinkIface);
        if (uplink == null) {
            throw new IOException("Не найдена таблица маршрутизации активной физической сети");
        }
        replaceEgressRule(iface, uplink.table);
        activeUplinkTable = uplink.table;
        activeUplinkIface = uplink.iface;
    }

    private void replaceEgressRule(String iface, String table) throws Exception {
        deleteRulesByPref(RULE_PREF_EGRESS);
        execChecked(
            "ip", "rule", "add",
            "pref", Integer.toString(RULE_PREF_EGRESS),
            "iif", iface,
            "from", CLIENT_CIDR,
            "lookup", table
        );
    }

    private void pumpTx(FileDescriptor fromNfqws, FileDescriptor toPacket, FileDescriptor wakeup) {
        byte[] buf = new byte[4096];
        StructPollfd[] poll = new StructPollfd[]{new StructPollfd(), new StructPollfd()};
        poll[0].fd = fromNfqws;
        poll[0].events = (short) OsConstants.POLLIN;
        poll[1].fd = wakeup;
        poll[1].events = (short) OsConstants.POLLIN;
        while (!closed.get() && fromNfqws.valid() && toPacket.valid() && wakeup.valid()) {
            try {
                // Event-driven infinite poll: 0 idle CPU wakeups until a packet or shutdown arrives.
                int ready = Os.poll(poll, -1);
                if (ready <= 0) continue;
                if (poll[1].revents != 0) break;
                if ((poll[0].revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) break;
                if ((poll[0].revents & OsConstants.POLLIN) == 0) continue;
                int len = Os.read(fromNfqws, buf, 0, buf.length);
                if (len <= 0) break;
                if (len < 14) continue;
                // Reply locally to ARP requests for the gateway IP so lwIP never stalls waiting on kernel ARP.
                if (isArpRequestForGateway(buf, len)) {
                    byte[] arpReply = buildArpReply(buf);
                    if (arpReply != null) {
                        Os.write(fromNfqws, arpReply, 0, arpReply.length);
                        continue;
                    }
                }
                Os.write(toPacket, buf, 0, len);
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN) continue;
                break;
            } catch (Throwable ignored) {
                break;
            }
        }
    }

    private void pumpRx(FileDescriptor fromPacket, FileDescriptor toNfqws, FileDescriptor wakeup) {
        byte[] buf = new byte[4096];
        StructPollfd[] poll = new StructPollfd[]{new StructPollfd(), new StructPollfd()};
        poll[0].fd = fromPacket;
        poll[0].events = (short) OsConstants.POLLIN;
        poll[1].fd = wakeup;
        poll[1].events = (short) OsConstants.POLLIN;
        while (!closed.get() && fromPacket.valid() && toNfqws.valid() && wakeup.valid()) {
            try {
                int ready = Os.poll(poll, -1);
                if (ready <= 0) continue;
                if (poll[1].revents != 0) break;
                if ((poll[0].revents & (OsConstants.POLLERR | OsConstants.POLLHUP | OsConstants.POLLNVAL)) != 0) break;
                if ((poll[0].revents & OsConstants.POLLIN) == 0) continue;
                int len = Os.read(fromPacket, buf, 0, buf.length);
                if (len < 14) continue;
                // Drop TX echo frames sent by lwIP itself (src MAC == CLIENT_MAC).
                if (matchesMac(buf, 6, CLIENT_MAC)) continue;
                // Forward only IPv4 (0x0800) and ARP (0x0806) addressed to our client MAC or broadcast.
                int etherType = ((buf[12] & 0xFF) << 8) | (buf[13] & 0xFF);
                if (etherType != 0x0800 && etherType != 0x0806) continue;
                if (!matchesMac(buf, 0, CLIENT_MAC) && !isBroadcastMac(buf, 0)) continue;
                Os.write(toNfqws, buf, 0, len);
            } catch (ErrnoException e) {
                if (e.errno == OsConstants.EINTR || e.errno == OsConstants.EAGAIN) continue;
                break;
            } catch (Throwable ignored) {
                break;
            }
        }
    }

    private boolean isArpRequestForGateway(byte[] frame, int len) {
        if (len < 42) return false;
        if (frame[12] != 0x08 || frame[13] != 0x06) return false; // ARP
        if (frame[20] != 0x00 || frame[21] != 0x01) return false; // Request
        return frame[38] == GATEWAY_IPV4[0] && frame[39] == GATEWAY_IPV4[1] &&
            frame[40] == GATEWAY_IPV4[2] && frame[41] == GATEWAY_IPV4[3];
    }

    private byte[] buildArpReply(byte[] req) {
        if (gatewayMac == null || gatewayMac.length != 6) return null;
        byte[] reply = new byte[42];
        System.arraycopy(req, 6, reply, 0, 6);       // dst MAC = requester
        System.arraycopy(gatewayMac, 0, reply, 6, 6); // src MAC = gateway
        reply[12] = 0x08;
        reply[13] = 0x06;
        reply[14] = 0x00;
        reply[15] = 0x01; // Ethernet
        reply[16] = 0x08;
        reply[17] = 0x00; // IPv4
        reply[18] = 6;
        reply[19] = 4;
        reply[20] = 0x00;
        reply[21] = 0x02; // Reply
        System.arraycopy(gatewayMac, 0, reply, 22, 6);
        System.arraycopy(GATEWAY_IPV4, 0, reply, 28, 4);
        System.arraycopy(req, 22, reply, 32, 6);
        System.arraycopy(req, 28, reply, 38, 4);
        return reply;
    }

    private static boolean matchesMac(byte[] frame, int offset, byte[] mac) {
        for (int i = 0; i < 6; i++) {
            if (frame[offset + i] != mac[i]) return false;
        }
        return true;
    }

    private static boolean isBroadcastMac(byte[] frame, int offset) {
        for (int i = 0; i < 6; i++) {
            if (frame[offset + i] != (byte) 0xFF) return false;
        }
        return true;
    }

    @SuppressLint("PrivateApi")
    static SocketAddress buildPacketSocketAddress(int protocol, int ifIndex) throws Exception {
        Class<?> clazz = Class.forName("android.system.PacketSocketAddress");
        // Android 8/9: (short, int)
        // Android 10-13: (int, int, byte[]) or (short, int)
        // Android 14+: (int, int, int, int, byte[]) or (int, int, byte[])
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 2 && params[1] == int.class) {
                ctor.setAccessible(true);
                if (params[0] == short.class) {
                    return (SocketAddress) ctor.newInstance((short) protocol, ifIndex);
                } else if (params[0] == int.class) {
                    return (SocketAddress) ctor.newInstance(protocol, ifIndex);
                }
            }
        }
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 3 && params[0] == int.class && params[1] == int.class && params[2] == byte[].class) {
                ctor.setAccessible(true);
                return (SocketAddress) ctor.newInstance(protocol, ifIndex, null);
            }
        }
        for (Constructor<?> ctor : clazz.getDeclaredConstructors()) {
            Class<?>[] params = ctor.getParameterTypes();
            if (params.length == 5 && params[4] == byte[].class) {
                ctor.setAccessible(true);
                Object p0 = params[0] == short.class ? (short) protocol : protocol;
                Object p2 = params[2] == short.class ? (short) 0 : 0;
                Object p3 = params[3] == byte.class ? (byte) 0 : 0;
                return (SocketAddress) ctor.newInstance(p0, ifIndex, p2, p3, null);
            }
        }
        throw new NoSuchMethodException("No compatible android.system.PacketSocketAddress constructor found");
    }

    private static byte[] readInterfaceMac(String iface) throws IOException {
        File sysMac = new File("/sys/class/net/" + iface + "/address");
        if (sysMac.isFile()) {
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(sysMac), StandardCharsets.US_ASCII))) {
                String line = reader.readLine();
                if (line != null) {
                    byte[] parsed = parseMac(line.trim());
                    if (parsed != null) return parsed;
                }
            }
        }
        NetworkInterface ni = NetworkInterface.getByName(iface);
        if (ni != null) {
            byte[] hw = ni.getHardwareAddress();
            if (hw != null && hw.length == 6) return Arrays.copyOf(hw, 6);
        }
        throw new IOException("Cannot read MAC address of " + iface);
    }

    static byte[] parseMac(String text) {
        String[] parts = text.split(":");
        if (parts.length != 6) return null;
        byte[] mac = new byte[6];
        for (int i = 0; i < 6; i++) {
            try {
                mac[i] = (byte) Integer.parseInt(parts[i], 16);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return mac;
    }

    static final class UplinkRoute {
        final String iface;
        final String table;

        UplinkRoute(String iface, String table) {
            this.iface = iface;
            this.table = table;
        }
    }

    static UplinkRoute resolveUplinkTable(String preferredIface) {
        String routes = execCapture("ip", "route", "show", "table", "all");
        UplinkRoute fromRoutes = parseUplinkFromRouteDump(routes, preferredIface);
        if (fromRoutes != null) return fromRoutes;

        // Fallback: inspect `ip rule show` for an explicit non-VPN lookup table matching preferredIface.
        if (preferredIface != null && !preferredIface.isEmpty()) {
            String rules = execCapture("ip", "rule", "show");
            for (String line : rules.split("\n")) {
                if (line.contains("lookup " + preferredIface)) {
                    return new UplinkRoute(preferredIface, preferredIface);
                }
            }
        }
        return null;
    }

    static UplinkRoute parseUplinkFromRouteDump(String routeDump, String preferredIface) {
        if (routeDump == null || routeDump.isEmpty()) return null;
        List<UplinkRoute> candidates = new ArrayList<>();
        for (String rawLine : routeDump.split("\n")) {
            String line = rawLine.trim();
            if (!line.startsWith("default ")) continue;
            Matcher m = ROUTE_TABLE_PATTERN.matcher(line);
            if (!m.find()) continue;
            String dev = m.group(1);
            String table = m.group(2);
            if (table == null || table.isEmpty()) table = "main";
            if (!isPhysicalUplinkDevice(dev)) continue;
            if ("local".equals(table) || "unspec".equals(table) || "local_network".equals(table)) continue;
            candidates.add(new UplinkRoute(dev, table));
        }
        if (candidates.isEmpty()) return null;
        if (preferredIface != null && !preferredIface.isEmpty()) {
            for (UplinkRoute c : candidates) {
                if (preferredIface.equals(c.iface) && !"main".equals(c.table)) return c;
            }
            for (UplinkRoute c : candidates) {
                if (preferredIface.equals(c.iface)) return c;
            }
        }
        // Prefer named per-network tables over `main`, then Ethernet -> Wi-Fi -> Cellular -> other.
        UplinkRoute best = null;
        int bestScore = Integer.MIN_VALUE;
        for (UplinkRoute c : candidates) {
            int score = 0;
            if (!"main".equals(c.table)) score += 100;
            if (c.iface.startsWith("eth")) score += 40;
            else if (c.iface.startsWith("wlan")) score += 30;
            else if (c.iface.startsWith("rmnet") || c.iface.startsWith("ccmni")) score += 20;
            else if (c.iface.startsWith("v4-")) score += 15;
            if (score > bestScore) {
                bestScore = score;
                best = c;
            }
        }
        return best;
    }

    static boolean isPhysicalUplinkDevice(String dev) {
        if (dev == null || dev.isEmpty()) return false;
        String lower = dev.toLowerCase(Locale.ROOT);
        // Allow 464XLAT CLAT interfaces (e.g., v4-rmnet_data0) used on IPv6-only mobile networks.
        return !lower.equals("lo")
            && !lower.startsWith("tun")
            && !lower.startsWith("tap")
            && !lower.startsWith("spltap")
            && !lower.startsWith("testtap")
            && !lower.startsWith("testtun")
            && !lower.startsWith("dummy");
    }

    private void closeHandlesQuietly() {
        // Signal both event-driven poll(-1) loops first so threads exit immediately.
        if (wakeupWriteFd != null && wakeupWriteFd.valid()) {
            try { Os.write(wakeupWriteFd, new byte[]{1}, 0, 1); } catch (Throwable ignored) { }
        }
        closeFd(wakeupWriteFd);
        wakeupWriteFd = null;
        joinQuietly(txThread);
        txThread = null;
        joinQuietly(rxThread);
        rxThread = null;
        closeFd(wakeupReadFd);
        wakeupReadFd = null;
        closeFd(bridgeRemoteFd);
        bridgeRemoteFd = null;
        closeFd(bridgeLocalFd);
        bridgeLocalFd = null;
        closeFd(afPacketFd);
        afPacketFd = null;
        if (testTapPfd != null) {
            try { testTapPfd.close(); } catch (IOException ignored) { }
            testTapPfd = null;
        }
    }

    private static void closeFd(FileDescriptor fd) {
        if (fd != null && fd.valid()) {
            try { Os.close(fd); } catch (ErrnoException ignored) { }
        }
    }

    private static void joinQuietly(Thread t) {
        if (t != null && t != Thread.currentThread()) {
            t.interrupt();
            try { t.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        }
    }

    private static void runCatchingIntOpt(FileDescriptor fd, int level, int option, int value) {
        try { Os.setsockoptInt(fd, level, option, value); } catch (Throwable ignored) { }
    }

    static void cleanupStaleStatic() {
        deleteRulesByPref(RULE_PREF_EGRESS);
        deleteRulesByPref(RULE_PREF_RETURN);
        clearLoopbackGuard();
        while (execIptablesQuiet("-D", "FORWARD", "-j", CHAIN_FWD)) { /* remove all jumps */ }
        execIptables("-F", CHAIN_FWD);
        execIptables("-X", CHAIN_FWD);
        while (execIptablesQuiet("-t", "nat", "-D", "POSTROUTING", "-j", CHAIN_NAT)) { /* remove all jumps */ }
        execIptables("-t", "nat", "-F", CHAIN_NAT);
        execIptables("-t", "nat", "-X", CHAIN_NAT);
        if (new File("/sys/class/net/" + HOST_IFACE).exists()) {
            execBestEffort("ip", "link", "del", HOST_IFACE);
        }
        if (new File("/sys/class/net/" + PEER_IFACE).exists()) {
            execBestEffort("ip", "link", "del", PEER_IFACE);
        }
    }

    /**
     * Builds an atomic iptables-restore script that restricts local TCP connections to
     * libnfqws2.so loopback SOCKS5 port(s) exclusively to UID 0 and the SplateVPN app UID.
     */
    static String buildLoopbackGuardRestoreScript(int appUid, List<Integer> ports) {
        StringBuilder sb = new StringBuilder();
        sb.append("*filter\n");
        sb.append(":").append(CHAIN_LO_GUARD).append(" - [0:0]\n");
        sb.append("-F ").append(CHAIN_LO_GUARD).append('\n');
        if (appUid > 0 && ports != null) {
            for (Integer portObj : ports) {
                if (portObj == null) continue;
                int p = portObj;
                if (p < 1 || p > 65535) continue;
                sb.append("-A ").append(CHAIN_LO_GUARD)
                    .append(" -d 127.0.0.1/32 -p tcp --dport ").append(p)
                    .append(" -m owner --uid-owner 0 -j RETURN\n");
                sb.append("-A ").append(CHAIN_LO_GUARD)
                    .append(" -d 127.0.0.1/32 -p tcp --dport ").append(p)
                    .append(" -m owner --uid-owner ").append(appUid).append(" -j RETURN\n");
                sb.append("-A ").append(CHAIN_LO_GUARD)
                    .append(" -d 127.0.0.1/32 -p tcp --dport ").append(p)
                    .append(" -j REJECT --reject-with tcp-reset\n");
            }
        }
        sb.append("COMMIT\n");
        return sb.toString();
    }

    /**
     * Best-effort UID isolation for Root libnfqws2.so loopback SOCKS5 port(s).
     * Fails open (clears guard) if xt_owner is unsupported so SplateVPN never locks itself out.
     */
    static boolean applyLoopbackGuard(int appUid, List<Integer> ports) {
        if (appUid <= 0 || ports == null || ports.isEmpty()) {
            clearLoopbackGuard();
            return false;
        }
        List<Integer> validPorts = new ArrayList<>();
        for (Integer p : ports) {
            if (p != null && p >= 1 && p <= 65535 && !validPorts.contains(p)) {
                validPorts.add(p);
            }
        }
        if (validPorts.isEmpty()) {
            clearLoopbackGuard();
            return false;
        }

        boolean populated = execIptablesRestore(buildLoopbackGuardRestoreScript(appUid, validPorts));
        if (!populated) {
            execIptables("-N", CHAIN_LO_GUARD);
            execIptables("-F", CHAIN_LO_GUARD);
            boolean ownerSupported = true;
            for (int p : validPorts) {
                String portStr = Integer.toString(p);
                boolean rootOk = execIptablesQuiet(
                    "-A", CHAIN_LO_GUARD, "-d", "127.0.0.1/32", "-p", "tcp", "--dport", portStr,
                    "-m", "owner", "--uid-owner", "0", "-j", "RETURN"
                );
                boolean appOk = execIptablesQuiet(
                    "-A", CHAIN_LO_GUARD, "-d", "127.0.0.1/32", "-p", "tcp", "--dport", portStr,
                    "-m", "owner", "--uid-owner", Integer.toString(appUid), "-j", "RETURN"
                );
                if (!rootOk || !appOk) {
                    ownerSupported = false;
                    break;
                }
                boolean rejectOk = execIptablesQuiet(
                    "-A", CHAIN_LO_GUARD, "-d", "127.0.0.1/32", "-p", "tcp", "--dport", portStr,
                    "-j", "REJECT", "--reject-with", "tcp-reset"
                );
                if (!rejectOk) {
                    execIptablesQuiet(
                        "-A", CHAIN_LO_GUARD, "-d", "127.0.0.1/32", "-p", "tcp", "--dport", portStr,
                        "-j", "DROP"
                    );
                }
            }
            if (!ownerSupported) {
                clearLoopbackGuard();
                return false;
            }
            populated = true;
        }

        while (execIptablesQuiet("-D", "OUTPUT", "-o", "lo", "-p", "tcp", "-j", CHAIN_LO_GUARD)) { /* deduplicate */ }
        if (!execIptablesQuiet("-I", "OUTPUT", "1", "-o", "lo", "-p", "tcp", "-j", CHAIN_LO_GUARD)) {
            clearLoopbackGuard();
            return false;
        }
        return populated;
    }

    static void clearLoopbackGuard() {
        while (execIptablesQuiet("-D", "OUTPUT", "-o", "lo", "-p", "tcp", "-j", CHAIN_LO_GUARD)) { /* remove all jumps */ }
        execIptables("-F", CHAIN_LO_GUARD);
        execIptables("-X", CHAIN_LO_GUARD);
    }

    static String buildIptablesRestoreScript(String iface) {
        return "*filter\n"
            + ":" + CHAIN_FWD + " - [0:0]\n"
            + "-F " + CHAIN_FWD + "\n"
            + "-A " + CHAIN_FWD + " -i " + iface + " -s " + CLIENT_CIDR + " -j ACCEPT\n"
            + "-A " + CHAIN_FWD + " -o " + iface + " -d " + CLIENT_CIDR + " -m conntrack --ctstate ESTABLISHED,RELATED -j ACCEPT\n"
            + "COMMIT\n"
            + "*nat\n"
            + ":" + CHAIN_NAT + " - [0:0]\n"
            + "-F " + CHAIN_NAT + "\n"
            + "-A " + CHAIN_NAT + " -s " + CLIENT_CIDR + " ! -o " + iface + " -j MASQUERADE\n"
            + "COMMIT\n";
    }

    private static boolean execIpBatch(String batchScript) {
        String bin = resolveBinary("ip");
        CmdResult res = runCmdWithStdin(Arrays.asList(bin, "-batch", "-"), batchScript, 4000);
        return res.code == 0;
    }

    private static boolean execIptablesRestore(String restoreScript) {
        String bin = resolveBinary("iptables-restore");
        CmdResult res = runCmdWithStdin(Arrays.asList(bin, "-w", "--noflush"), restoreScript, 4000);
        if (res.code == 0) return true;
        if (res.output.contains("unknown option") || res.output.contains("invalid option")) {
            return runCmdWithStdin(Arrays.asList(bin, "--noflush"), restoreScript, 4000).code == 0;
        }
        return false;
    }

    private static void deleteRulesByPref(int pref) {
        for (int i = 0; i < 8; i++) {
            if (execExitCode("ip", "rule", "del", "pref", Integer.toString(pref)) != 0) break;
        }
    }

    private static String readSysctl(String path) {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(new FileInputStream(path), StandardCharsets.US_ASCII))) {
            String line = reader.readLine();
            return line == null ? null : line.trim();
        } catch (IOException ignored) {
            return null;
        }
    }

    private static void writeSysctl(String path, String value) {
        try (FileOutputStream out = new FileOutputStream(path)) {
            out.write(value.getBytes(StandardCharsets.US_ASCII));
            out.flush();
        } catch (IOException ignored) {
        }
    }

    private static String resolveBinary(String name) {
        String[] candidates = {"/system/bin/" + name, "/system/xbin/" + name, "/vendor/bin/" + name};
        for (String path : candidates) {
            if (new File(path).canExecute()) return path;
        }
        return name;
    }

    private static void execChecked(String binary, String... args) throws IOException {
        List<String> cmd = new ArrayList<>(args.length + 1);
        cmd.add(resolveBinary(binary));
        cmd.addAll(Arrays.asList(args));
        CmdResult res = runCmd(cmd, 5000);
        if (res.code != 0) {
            throw new IOException(binary + " " + String.join(" ", args) + " failed (" + res.code + "): " + res.output);
        }
    }

    private static void execBestEffort(String binary, String... args) {
        List<String> cmd = new ArrayList<>(args.length + 1);
        cmd.add(resolveBinary(binary));
        cmd.addAll(Arrays.asList(args));
        runCmd(cmd, 3000);
    }

    private static int execExitCode(String binary, String... args) {
        List<String> cmd = new ArrayList<>(args.length + 1);
        cmd.add(resolveBinary(binary));
        cmd.addAll(Arrays.asList(args));
        return runCmd(cmd, 3000).code;
    }

    private static String execCapture(String binary, String... args) {
        List<String> cmd = new ArrayList<>(args.length + 1);
        cmd.add(resolveBinary(binary));
        cmd.addAll(Arrays.asList(args));
        return runCmd(cmd, 3000).output;
    }

    private static void execIptables(String... args) {
        execIptablesQuiet(args);
    }

    private static boolean execIptablesQuiet(String... args) {
        String bin = resolveBinary("iptables");
        List<String> withWait = new ArrayList<>(args.length + 2);
        withWait.add(bin);
        withWait.add("-w");
        withWait.addAll(Arrays.asList(args));
        CmdResult res = runCmd(withWait, 4000);
        if (res.code == 0) return true;
        if (res.output.contains("unknown option") || res.output.contains("invalid option")) {
            List<String> plain = new ArrayList<>(args.length + 1);
            plain.add(bin);
            plain.addAll(Arrays.asList(args));
            return runCmd(plain, 4000).code == 0;
        }
        return false;
    }

    private static void execIptablesChecked(String... args) throws IOException {
        String bin = resolveBinary("iptables");
        List<String> withWait = new ArrayList<>(args.length + 2);
        withWait.add(bin);
        withWait.add("-w");
        withWait.addAll(Arrays.asList(args));
        CmdResult res = runCmd(withWait, 4000);
        if (res.code == 0) return;
        if (res.output.contains("unknown option") || res.output.contains("invalid option")) {
            List<String> plain = new ArrayList<>(args.length + 1);
            plain.add(bin);
            plain.addAll(Arrays.asList(args));
            res = runCmd(plain, 4000);
            if (res.code == 0) return;
        }
        throw new IOException("iptables " + String.join(" ", args) + " failed (" + res.code + "): " + res.output);
    }

    private static final class CmdResult {
        final int code;
        final String output;

        CmdResult(int code, String output) {
            this.code = code;
            this.output = output;
        }
    }

    static CmdResult runCmd(List<String> cmd, long timeoutMs) {
        return runCmdWithStdin(cmd, null, timeoutMs);
    }

    static CmdResult runCmdWithStdin(List<String> cmd, String stdinText, long timeoutMs) {
        java.lang.Process proc = null;
        try {
            proc = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            final java.lang.Process started = proc;
            final StringBuilder out = new StringBuilder();
            Thread drainer = new Thread(() -> {
                try (BufferedReader reader = new BufferedReader(new InputStreamReader(started.getInputStream(), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        synchronized (out) {
                            if (out.length() < 65536) {
                                if (out.length() > 0) out.append('\n');
                                out.append(line);
                            }
                        }
                    }
                } catch (IOException ignored) {
                }
            }, "root-cmd-drain");
            drainer.setDaemon(true);
            drainer.start();
            if (stdinText != null) {
                try (java.io.OutputStream in = proc.getOutputStream()) {
                    in.write(stdinText.getBytes(StandardCharsets.UTF_8));
                    in.flush();
                } catch (IOException ignored) {
                }
            }
            if (!proc.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                proc.destroyForcibly();
                try { drainer.join(300); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                return new CmdResult(-1, "timeout");
            }
            try { drainer.join(500); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
            synchronized (out) {
                return new CmdResult(proc.exitValue(), out.toString());
            }
        } catch (Exception e) {
            if (proc != null) proc.destroyForcibly();
            return new CmdResult(-1, e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }
}
