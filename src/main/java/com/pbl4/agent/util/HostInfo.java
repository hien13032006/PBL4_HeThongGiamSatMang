package com.pbl4.agent.util;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HostInfo {
    private static final Logger log = LoggerFactory.getLogger(HostInfo.class);
    private static final Pattern WINDOWS_SPEED = Pattern.compile(
            "^\\s*([0-9]+(?:[.,][0-9]+)?)\\s*(bps|kbps|mbps|gbps|tbps)\\s*$",
            Pattern.CASE_INSENSITIVE);

    public static String getHostname() {
        try {
            return InetAddress.getLocalHost().getHostName();
        } catch (UnknownHostException e) {
            return "unknown-host";
        }
    }

    /** Dấu hiệu nhận biết card mạng ảo (máy ảo, WSL, Docker, VPN...). */
    private static final List<String> VIRTUAL_MARKERS = List.of(
            "vmware", "virtualbox", "vbox", "hyper-v", "vethernet", "wsl", "docker", "virtual",
            "tap-", "tunnel", "pseudo", "loopback", "bluetooth", "npcap", "wan miniport", "teredo", "isatap");
    /** Tiền tố MAC của card ảo VMware (00:50:56, 00:0C:29, 00:05:69), VirtualBox (08:00:27), Hyper-V (00:15:5D). */
    private static final List<String> VIRTUAL_MAC_PREFIXES = List.of("00:50:56", "00:0C:29", "00:05:69", "08:00:27", "00:15:5D");

    public static NetworkDetails getPrimaryNetworkDetails() {
        return getPrimaryNetworkDetails(null, 0);
    }

    /**
     * Chọn card mạng chính theo thứ tự:
     * 1. Card chỉ định trong biến môi trường PBL4_NIC_NAME.
     * 2. Card mà hệ điều hành dùng để đi tới Server (tra bảng định tuyến, không gửi gói nào).
     * 3. Nếu Server là localhost: card của tuyến mặc định ra Internet.
     * 4. Card thật đang hoạt động (bỏ card ảo, loopback, địa chỉ 169.254.x.x).
     */
    public static NetworkDetails getPrimaryNetworkDetails(String serverHost, int serverPort) {
        try {
            NetworkInterface forced = findForcedInterface();
            if (forced != null) {
                InetAddress address = firstUsableIpv4(forced);
                if (address != null) {
                    log.info("Using network interface from PBL4_NIC_NAME: {}", forced.getName());
                    return details(forced, address);
                }
                log.warn("PBL4_NIC_NAME={} has no usable IPv4 address; selecting automatically", forced.getName());
            }

            if (serverHost != null && !serverHost.isBlank()) {
                NetworkDetails viaServer = detailsForRoute(serverHost, serverPort > 0 ? serverPort : 9999);
                if (viaServer != null) {
                    return viaServer;
                }
            }

            // Server ở localhost (hoặc không xác định được tuyến): dùng tuyến mặc định ra Internet
            NetworkDetails viaDefaultRoute = detailsForRoute("8.8.8.8", 53);
            if (viaDefaultRoute != null) {
                return viaDefaultRoute;
            }

            var interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                NetworkInterface nic = interfaces.nextElement();
                if (nic.isUp() && !nic.isLoopback() && !isVirtual(nic)) {
                    InetAddress address = firstUsableIpv4(nic);
                    if (address != null) {
                        return details(nic, address);
                    }
                }
            }
        } catch (SocketException e) {
            log.warn("Unable to enumerate network interfaces", e);
        }

        // Cuối cùng: cách cũ
        try {
            InetAddress primaryAddress = InetAddress.getLocalHost();
            NetworkInterface primaryInterface = NetworkInterface.getByInetAddress(primaryAddress);
            if (primaryInterface != null) {
                return details(primaryInterface, primaryAddress);
            }
        } catch (UnknownHostException | SocketException e) {
            log.warn("Unable to resolve the primary network interface", e);
        }
        return new NetworkDetails(null, null, null, null);
    }

    /** Card mạng mà hệ điều hành dùng để đi tới target; null nếu tuyến đi qua loopback / 169.254.x.x. */
    private static NetworkDetails detailsForRoute(String target, int port) {
        InetAddress source = routeSourceAddress(target, port);
        if (source == null || source.isLoopbackAddress() || source.isLinkLocalAddress() || source.isAnyLocalAddress()) {
            return null;
        }
        try {
            NetworkInterface nic = NetworkInterface.getByInetAddress(source);
            return nic != null ? details(nic, source) : null;
        } catch (SocketException e) {
            return null;
        }
    }

    // connect() trên UDP chỉ chọn tuyến của hệ điều hành, không gửi gói nào ra mạng
    private static InetAddress routeSourceAddress(String target, int port) {
        try (java.net.DatagramSocket socket = new java.net.DatagramSocket()) {
            socket.connect(new java.net.InetSocketAddress(target, port));
            InetAddress local = socket.getLocalAddress();
            return (local instanceof java.net.Inet4Address) ? local : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static NetworkInterface findForcedInterface() throws SocketException {
        String name = System.getenv("PBL4_NIC_NAME");
        if (name == null || name.isBlank()) {
            return null;
        }
        String wanted = name.trim().toLowerCase(Locale.ROOT);
        var interfaces = NetworkInterface.getNetworkInterfaces();
        while (interfaces != null && interfaces.hasMoreElements()) {
            NetworkInterface nic = interfaces.nextElement();
            String display = nic.getDisplayName() == null ? "" : nic.getDisplayName().toLowerCase(Locale.ROOT);
            if (nic.getName().equalsIgnoreCase(wanted) || display.equals(wanted)) {
                return nic;
            }
        }
        log.warn("PBL4_NIC_NAME={} does not match any network interface", name);
        return null;
    }

    private static InetAddress firstUsableIpv4(NetworkInterface nic) {
        var addresses = nic.getInetAddresses();
        while (addresses.hasMoreElements()) {
            InetAddress address = addresses.nextElement();
            if (address instanceof java.net.Inet4Address && !address.isLoopbackAddress() && !address.isLinkLocalAddress()) {
                return address;
            }
        }
        return null;
    }

    static boolean isVirtual(NetworkInterface nic) {
        String text = (nic.getName() + " " + (nic.getDisplayName() == null ? "" : nic.getDisplayName())).toLowerCase(Locale.ROOT);
        for (String marker : VIRTUAL_MARKERS) {
            if (text.contains(marker)) {
                return true;
            }
        }
        try {
            byte[] mac = nic.getHardwareAddress();
            if (mac != null && mac.length >= 3) {
                String prefix = String.format("%02X:%02X:%02X", mac[0], mac[1], mac[2]);
                return VIRTUAL_MAC_PREFIXES.contains(prefix);
            }
        } catch (SocketException ignored) {
        }
        return false;
    }

    private static NetworkDetails details(NetworkInterface networkInterface, InetAddress address) {
        String macAddress = null;
        try {
            byte[] macBytes = networkInterface.getHardwareAddress();
            if (macBytes != null) {
                StringBuilder builder = new StringBuilder();
                for (int i = 0; i < macBytes.length; i++) {
                    builder.append(String.format("%02X%s", macBytes[i], (i < macBytes.length - 1) ? ":" : ""));
                }
                macAddress = builder.toString();
            }
        } catch (SocketException e) {
            log.warn("Unable to read MAC address for interface {}", networkInterface.getName(), e);
        }
        return new NetworkDetails(
                address.getHostAddress(),
                macAddress,
                networkInterface.getName(),
                getMaxSpeedMbps(networkInterface)
        );
    }

    private static Long getMaxSpeedMbps(NetworkInterface networkInterface) {
        String override = System.getenv("PBL4_LINK_SPEED_MBPS");
        if (override != null && !override.isBlank()) {
            try {
                long speed = Long.parseLong(override.trim());
                if (speed > 0) {
                    return speed;
                }
            } catch (NumberFormatException e) {
                log.warn("Invalid PBL4_LINK_SPEED_MBPS value: {}", override);
            }
        }
        String osName = System.getProperty("os.name", "").toLowerCase(Locale.ROOT);
        if (osName.contains("linux")) {
            Path speedFile = Path.of("/sys/class/net", networkInterface.getName(), "speed");
            try {
                long speed = Long.parseLong(Files.readString(speedFile).trim());
                return speed > 0 ? speed : null;
            } catch (IOException | NumberFormatException e) {
                log.warn("Unable to read link speed for network interface {}", networkInterface.getName(), e);
                return null;
            }
        }

        if (osName.contains("win")) {
            // Gọi PowerShell mất vài giây: nhớ kết quả 60 giây vì Agent đọc lại mỗi lần kết nối tới Server
            String key = networkInterface.getName();
            CachedSpeed cached = SPEED_CACHE.get(key);
            if (cached != null && System.currentTimeMillis() - cached.at() < SPEED_CACHE_MS) {
                return cached.mbps();
            }
            Long speed = getWindowsMaxSpeedMbps(networkInterface.getIndex(), networkInterface.getName());
            SPEED_CACHE.put(key, new CachedSpeed(speed, System.currentTimeMillis()));
            return speed;
        }

        log.warn("Maximum link speed lookup is unsupported on this operating system: {}", osName);
        return null;
    }

    private static Long getWindowsMaxSpeedMbps(int interfaceIndex, String interfaceName) {
        Process process = null;
        try {
            process = new ProcessBuilder(
                    "powershell.exe",
                    "-NoProfile",
                    "-NonInteractive",
                    "-Command",
                    "(Get-NetAdapter -InterfaceIndex " + interfaceIndex + " -ErrorAction Stop).LinkSpeed"
            ).redirectErrorStream(true).start();
            // PowerShell khởi động nguội (lúc Agent vừa chạy) thường mất 3–6 giây; 3 giây là quá ngắn
            if (!process.waitFor(10, TimeUnit.SECONDS)) {
                process.destroyForcibly();
                log.warn("Timed out reading link speed for network interface {}", interfaceName);
                return null;
            }

            String output = new String(process.getInputStream().readAllBytes()).trim();
            if (process.exitValue() != 0) {
                log.warn("Unable to read link speed for network interface {}: {}", interfaceName, output);
                return null;
            }
            return parseWindowsSpeedMbps(output);
        } catch (IOException e) {
            log.warn("Unable to read link speed for network interface {}", interfaceName, e);
            return null;
        } catch (InterruptedException e) {
            if (process != null) {
                process.destroyForcibly();
            }
            Thread.currentThread().interrupt();
            log.warn("Interrupted while reading link speed for network interface {}", interfaceName, e);
            return null;
        }
    }

    static Long parseWindowsSpeedMbps(String output) {
        Matcher matcher = WINDOWS_SPEED.matcher(output);
        if (!matcher.matches()) {
            log.warn("Unrecognized network interface link speed: {}", output);
            return null;
        }

        BigDecimal value = new BigDecimal(matcher.group(1).replace(',', '.'));
        String unit = matcher.group(2).toLowerCase(Locale.ROOT);
        int decimalShift = switch (unit) {
            case "bps" -> -6;
            case "kbps" -> -3;
            case "mbps" -> 0;
            case "gbps" -> 3;
            case "tbps" -> 6;
            default -> throw new IllegalStateException("Unsupported link speed unit: " + unit);
        };
        return value.movePointRight(decimalShift).setScale(0, RoundingMode.HALF_UP).longValue();
    }

    public static String getOsName() {
        return System.getProperty("os.name", "unknown");
    }

    public static List<String> getNetworkInterfaces() {
        List<String> interfaces = new ArrayList<>();
        try {
            var en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                var nic = en.nextElement();
                if (nic.isUp() && nic.getInterfaceAddresses() != null && !nic.isLoopback()) {
                    interfaces.add(nic.getName());
                }
            }
        } catch (SocketException e) {
            interfaces.add("unknown");
        }
        return interfaces;
    }

    private record CachedSpeed(Long mbps, long at) {
    }

    private static final long SPEED_CACHE_MS = 60_000;
    private static final java.util.Map<String, CachedSpeed> SPEED_CACHE = new java.util.concurrent.ConcurrentHashMap<>();

    public record NetworkDetails(String ipAddress, String macAddress, String nicName, Long maxSpeedMbps) {
    }
}
