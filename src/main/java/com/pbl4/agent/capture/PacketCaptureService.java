package com.pbl4.agent.capture;

import com.sun.jna.Function;
import com.sun.jna.Native;
import com.sun.jna.NativeLibrary;
import com.sun.jna.WString;
import org.pcap4j.core.*;
import org.pcap4j.packet.Packet;
import org.pcap4j.packet.IpV4Packet;
import org.pcap4j.packet.IpV6Packet;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.net.InetAddress;
import java.net.NetworkInterface;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Bắt gói tin để đo băng thông và số gói/giây.
 * Chỉ bắt trên card mạng chính (card có IP mà Agent báo cho Server), ở chế độ thường (không promiscuous),
 * để không cộng trùng lưu lượng loopback / card ảo và để % băng thông so đúng với tốc độ của card đó.
 * Danh sách IP của máy được làm mới định kỳ nên vẫn đếm đúng khi IP đổi (DHCP cấp IP mới).
 */
public class PacketCaptureService implements AutoCloseable {
    private static final Logger log = LoggerFactory.getLogger(PacketCaptureService.class);
    private static final long ADDRESS_REFRESH_MS = 5_000;
    private static final long REOPEN_DELAY_MS = 5_000;

    private final AtomicLong rxBytes = new AtomicLong();
    private final AtomicLong txBytes = new AtomicLong();
    private final AtomicLong totalPackets = new AtomicLong();
    private final AtomicLong rxPackets = new AtomicLong();
    private final AtomicLong txPackets = new AtomicLong();
    private volatile Set<InetAddress> localAddresses = Set.of();
    private final List<PcapHandle> handles = new CopyOnWriteArrayList<>();
    private final Set<String> capturedDevices = Collections.synchronizedSet(new HashSet<>());
    private volatile boolean running = true;
    private volatile boolean nativeReady = false;

    public List<String> listNetworkInterfaces() {
        List<String> names = new ArrayList<>();
        try {
            for (PcapNetworkInterface device : Pcaps.findAllDevs()) {
                names.add(device.getName());
            }
        } catch (PcapNativeException | UnsatisfiedLinkError e) {
            log.warn("Unable to list network devices because native packet capture support is unavailable on this host.", e);
        }
        return names;
    }

    /** Bắt gói trên mọi card có IP (trừ loopback). Giữ lại để tương thích; nên dùng {@link #start(String)}. */
    public void start() {
        start(null);
    }

    /**
     * @param primaryIp IP của card mạng chính (card Agent báo cho Server). null hoặc không tìm thấy
     *                  thì bắt trên mọi card có IP, trừ loopback.
     */
    public void start(String primaryIp) {
        refreshLocalAddresses();
        Thread refresher = new Thread(() -> {
            while (running) {
                try {
                    Thread.sleep(ADDRESS_REFRESH_MS);
                } catch (InterruptedException e) {
                    return;
                }
                refreshLocalAddresses();
            }
        }, "local-address-refresh");
        refresher.setDaemon(true);
        refresher.start();

        try {
            configureNpcapLibraryPath();
            List<PcapNetworkInterface> devices = selectDevices(Pcaps.findAllDevs(), primaryIp);
            nativeReady = true;
            for (PcapNetworkInterface device : devices) {
                openAndCapture(device.getName());
            }
            if (devices.isEmpty()) {
                log.warn("No network interface was available for packet capture.");
            }
        } catch (PcapNativeException | UnsatisfiedLinkError e) {
            log.warn("Pcap4J cannot open the network interface. This is expected on machines without Npcap/libpcap support; continuing without packet capture.", e);
        }
    }

    /** Card chính nếu khớp được IP, ngược lại mọi card có IP (trừ loopback). */
    static List<PcapNetworkInterface> selectDevices(List<PcapNetworkInterface> all, String primaryIp) {
        if (primaryIp != null && !primaryIp.isBlank()) {
            for (PcapNetworkInterface device : all) {
                for (PcapAddress address : device.getAddresses()) {
                    if (address.getAddress() != null && primaryIp.equals(address.getAddress().getHostAddress())) {
                        return List.of(device);
                    }
                }
            }
            log.warn("No capture device has IP {}; capturing on every non-loopback interface instead", primaryIp);
        }
        List<PcapNetworkInterface> result = new ArrayList<>();
        for (PcapNetworkInterface device : all) {
            if (!device.isLoopBack() && !device.getAddresses().isEmpty()) {
                result.add(device);
            }
        }
        return result;
    }

    private void openAndCapture(String deviceName) {
        if (!capturedDevices.add(deviceName)) {
            return;
        }
        Thread captureThread = new Thread(() -> captureWithReopen(deviceName), "packet-capture-" + deviceName);
        captureThread.setDaemon(true);
        captureThread.start();
    }

    // Card mạng tạm mất (tắt Wi-Fi, rút cáp...) làm vòng bắt gói dừng: thử mở lại sau vài giây
    private void captureWithReopen(String deviceName) {
        boolean firstAttempt = true;
        while (running) {
            PcapHandle handle = null;
            try {
                PcapNetworkInterface device = Pcaps.getDevByName(deviceName);
                if (device != null) {
                    handle = device.openLive(65536, PcapNetworkInterface.PromiscuousMode.NONPROMISCUOUS, 10);
                    handles.add(handle);
                    log.info("{} packet capture on interface {} ({})", firstAttempt ? "Started" : "Restarted",
                            deviceName, device.getDescription());
                    firstAttempt = false;
                    captureLoop(handle);
                }
            } catch (PcapNativeException | UnsatisfiedLinkError e) {
                log.warn("Unable to open packet capture on interface {}: {}", deviceName, e.getMessage());
            } finally {
                if (handle != null) {
                    handles.remove(handle);
                    try {
                        handle.close();
                    } catch (Exception ignored) {
                    }
                }
            }
            if (!running) {
                return;
            }
            try {
                Thread.sleep(REOPEN_DELAY_MS);
            } catch (InterruptedException e) {
                return;
            }
        }
    }

    private void refreshLocalAddresses() {
        Set<InetAddress> addresses = new HashSet<>();
        try {
            var interfaces = NetworkInterface.getNetworkInterfaces();
            while (interfaces != null && interfaces.hasMoreElements()) {
                addresses.addAll(Collections.list(interfaces.nextElement().getInetAddresses()));
            }
        } catch (Exception e) {
            log.debug("Unable to refresh local addresses", e);
            return;
        }
        if (!addresses.isEmpty()) {
            localAddresses = Set.copyOf(addresses);
        }
    }

    private void configureNpcapLibraryPath() {
        if (!System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win")) {
            return;
        }

        String[] candidateDirs = {
                System.getenv("NPCAP_HOME"),
                System.getenv("NPCAP_ROOT"),
                "C:\\Windows\\System32\\Npcap",
                "C:\\Windows\\SysWOW64\\Npcap",
                "C:\\Program Files\\Npcap"
        };

        for (String dir : candidateDirs) {
            if (dir == null || dir.isBlank()) {
                continue;
            }

            Path libraryDir = Path.of(dir);
            if (!Files.isRegularFile(libraryDir.resolve("wpcap.dll"))
                    || !Files.isRegularFile(libraryDir.resolve("Packet.dll"))) {
                continue;
            }

            try {
                Function setDllDirectory = NativeLibrary.getInstance("kernel32")
                        .getFunction("SetDllDirectoryW", Function.ALT_CONVENTION);
                int result = setDllDirectory.invokeInt(new Object[]{new WString(libraryDir.toString())});
                if (result == 0) {
                    log.warn("Windows rejected the Npcap DLL directory {} (error {}).",
                            libraryDir, Native.getLastError());
                    continue;
                }

                String path = libraryDir.toString();
                System.setProperty("jna.library.path", path);
                NativeLibrary.addSearchPath("wpcap", path);
                NativeLibrary.addSearchPath("Packet", path);
                log.info("Configured Windows and JNA DLL search paths for Npcap: {}", path);
                return;
            } catch (UnsatisfiedLinkError | RuntimeException e) {
                log.warn("Unable to configure Windows DLL search path for Npcap at {}.", libraryDir, e);
            }
        }

        log.warn("Npcap DLLs were not found in the standard directories or NPCAP_HOME/NPCAP_ROOT.");
    }

    private void captureLoop(PcapHandle handle) {
        try {
            while (running && handle.isOpen()) {
                Packet packet = handle.getNextPacket();
                if (packet == null) {
                    continue;
                }

                if (packet.contains(IpV4Packet.class)) {
                    var ip = packet.get(IpV4Packet.class);
                    recordPacket(packet, ip.getHeader().getSrcAddr(), ip.getHeader().getDstAddr());
                } else if (packet.contains(IpV6Packet.class)) {
                    var ip = packet.get(IpV6Packet.class);
                    recordPacket(packet, ip.getHeader().getSrcAddr(), ip.getHeader().getDstAddr());
                }
            }
        } catch (Exception e) {
            if (running) {
                log.warn("Packet capture loop ended unexpectedly; will try to reopen the interface.", e);
            }
        }
    }

    private void recordPacket(Packet packet, InetAddress source, InetAddress destination) {
        byte[] data = packet.getRawData();
        long packetLength = data == null ? 0 : data.length;
        Set<InetAddress> local = localAddresses;
        boolean incoming = local.contains(destination);
        boolean outgoing = local.contains(source);
        if (!incoming && !outgoing) {
            return;
        }

        totalPackets.incrementAndGet();
        if (incoming) {
            rxBytes.addAndGet(packetLength);
            rxPackets.incrementAndGet();
        }
        if (outgoing) {
            txBytes.addAndGet(packetLength);
            txPackets.incrementAndGet();
        }
    }

    public boolean isNativeReady() {
        return nativeReady;
    }

    public long getRxBytes() {
        return rxBytes.get();
    }

    public long getTxBytes() {
        return txBytes.get();
    }

    public long getTotalPackets() {
        return totalPackets.get();
    }

    public long getRxPackets() {
        return rxPackets.get();
    }

    public long getTxPackets() {
        return txPackets.get();
    }

    public void stop() {
        running = false;
        for (PcapHandle handle : handles) {
            try {
                handle.close();
            } catch (Exception e) {
                log.debug("Failed to close packet handle", e);
            }
        }
    }

    @Override
    public void close() {
        stop();
    }
}
