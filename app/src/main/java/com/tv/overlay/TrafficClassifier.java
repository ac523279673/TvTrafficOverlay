package com.tv.overlay;

/**
 * 按对端地址判断内外网。
 *
 * 内网：RFC1918（10/8、172.16/12、192.168/16）、IPv6 ULA（fc00::/7）、
 * 链路本地（169.254/16、fe80::/10）与回环（127/8、::1）。
 * 公网：其余地址；100.64.0.0/10 运营商级 NAT 按需求计入公网侧。
 */
final class TrafficClassifier {

    static final int CLASS_INVALID = -1;
    static final int CLASS_LAN = 0;
    static final int CLASS_WAN = 1;

    private TrafficClassifier() {
    }

    /** 判断原始 IPv4/IPv6 地址（4 或 16 字节）是否属于内网。 */
    static boolean isPrivate(byte[] addr) {
        if (addr == null) return false;
        if (addr.length == 4) return isPrivateV4(addr, 0);
        if (addr.length != 16) return false;
        // IPv4-mapped IPv6 ::ffff:a.b.c.d 按 IPv4 规则处理
        boolean mapped = true;
        for (int i = 0; i < 10; i++) {
            if (addr[i] != 0) {
                mapped = false;
                break;
            }
        }
        if (mapped && (addr[10] & 0xFF) == 0xFF && (addr[11] & 0xFF) == 0xFF) {
            return isPrivateV4(addr, 12);
        }
        // ::1 回环
        boolean loopback = true;
        for (int i = 0; i < 15; i++) {
            if (addr[i] != 0) {
                loopback = false;
                break;
            }
        }
        if (loopback && addr[15] == 1) return true;
        int b0 = addr[0] & 0xFF;
        int b1 = addr[1] & 0xFF;
        // fc00::/7 IPv6 ULA
        if ((b0 & 0xFE) == 0xFC) return true;
        // fe80::/10 IPv6 链路本地
        if (b0 == 0xFE && (b1 & 0xC0) == 0x80) return true;
        return false;
    }

    private static boolean isPrivateV4(byte[] addr, int off) {
        int a = addr[off] & 0xFF;
        int b = addr[off + 1] & 0xFF;
        int c = addr[off + 2] & 0xFF;
        if (a == 10) return true;                         // 10.0.0.0/8
        if (a == 172 && b >= 16 && b <= 31) return true;  // 172.16.0.0/12
        if (a == 192 && b == 168) return true;            // 192.168.0.0/16
        if (a == 127) return true;                        // 127.0.0.0/8 回环
        if (a == 169 && b == 254) return true;            // 169.254.0.0/16 链路本地
        // 100.64.0.0/10 运营商级 NAT 明确归公网，不在此返回 true
        return false;
    }

    /** 判断点分十进制 IPv4 字符串是否属于内网（供独立核对使用）。 */
    static boolean isPrivateIpv4String(String ip) {
        byte[] addr = parseIpv4String(ip);
        return addr != null && isPrivateV4(addr, 0);
    }

    static byte[] parseIpv4String(String ip) {
        if (ip == null) return null;
        String[] p = ip.split("\\.");
        if (p.length != 4) return null;
        byte[] out = new byte[4];
        try {
            for (int i = 0; i < 4; i++) {
                int v = Integer.parseInt(p[i]);
                if (v < 0 || v > 255) return null;
                out[i] = (byte) v;
            }
        } catch (Throwable t) {
            return null;
        }
        return out;
    }

    static boolean isUnspecified(byte[] addr) {
        if (addr == null) return true;
        for (byte b : addr) {
            if (b != 0) return false;
        }
        return true;
    }

    /**
     * 解析 /proc/net/{tcp,tcp6,udp,udp6} 的远端地址列（形如 081FA8C0:01BB）。
     * 返回 CLASS_LAN / CLASS_WAN；未指定地址或非法输入返回 CLASS_INVALID。
     */
    static int classifyProcNetRemote(String hexAddrPort, boolean ipv6) {
        if (hexAddrPort == null) return CLASS_INVALID;
        int colon = hexAddrPort.lastIndexOf(':');
        if (colon <= 0) return CLASS_INVALID;
        String hex = hexAddrPort.substring(0, colon);
        String port = hexAddrPort.substring(colon + 1);
        if (port.equalsIgnoreCase("0000")) {
            // 监听/未连接 socket 的远端端口为 0；仍继续判断地址是否全零
        }
        byte[] addr = ipv6 ? parseProcNetIpv6(hex) : parseProcNetIpv4(hex);
        if (addr == null || isUnspecified(addr)) return CLASS_INVALID;
        return isPrivate(addr) ? CLASS_LAN : CLASS_WAN;
    }

    private static byte[] parseProcNetIpv4(String hex) {
        if (hex == null || hex.length() != 8) return null;
        try {
            long v = Long.parseLong(hex, 16);
            return new byte[]{
                    (byte) (v & 0xFF),
                    (byte) ((v >> 8) & 0xFF),
                    (byte) ((v >> 16) & 0xFF),
                    (byte) ((v >> 24) & 0xFF)
            };
        } catch (Throwable t) {
            return null;
        }
    }

    private static byte[] parseProcNetIpv6(String hex) {
        if (hex == null || hex.length() != 32) return null;
        byte[] out = new byte[16];
        try {
            // /proc/net/tcp6 按 4 个 32 位小端字输出，每个字的字节序需要反转
            for (int w = 0; w < 4; w++) {
                long v = Long.parseLong(hex.substring(w * 8, w * 8 + 8), 16);
                int base = w * 4;
                out[base] = (byte) (v & 0xFF);
                out[base + 1] = (byte) ((v >> 8) & 0xFF);
                out[base + 2] = (byte) ((v >> 16) & 0xFF);
                out[base + 3] = (byte) ((v >> 24) & 0xFF);
            }
        } catch (Throwable t) {
            return null;
        }
        return out;
    }
}