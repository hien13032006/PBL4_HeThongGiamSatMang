package com.pbl4.agent.metrics;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class IcmpPingProbeTest {

    @Test
    void parsesEnglishWindowsAndLinuxOutput() {
        assertEquals(12.0, IcmpPingProbe.parseRttMillis("Reply from 8.8.8.8: bytes=32 time=12ms TTL=117"));
        assertEquals(0.5, IcmpPingProbe.parseRttMillis("Reply from 127.0.0.1: bytes=32 time<1ms TTL=128"));
        assertEquals(0.045, IcmpPingProbe.parseRttMillis("64 bytes from 10.0.0.1: icmp_seq=1 ttl=64 time=0.045 ms"));
    }

    @Test
    void parsesLocalizedWindowsOutput() {
        assertEquals(12.0, IcmpPingProbe.parseRttMillis("Trả lời từ 8.8.8.8: byte=32 thời gian=12ms TTL=117"));
        assertEquals(7.0, IcmpPingProbe.parseRttMillis("Antwort von 8.8.8.8: Bytes=32 Zeit=7ms TTL=117"));
    }

    @Test
    void noReplyMeansNoLatency() {
        assertNull(IcmpPingProbe.parseRttMillis("Request timed out."));
        assertNull(IcmpPingProbe.parseRttMillis("Reply from 10.0.0.1: Destination host unreachable."));
    }
}
