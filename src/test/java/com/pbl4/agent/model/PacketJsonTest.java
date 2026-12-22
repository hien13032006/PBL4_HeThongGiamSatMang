package com.pbl4.agent.model;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PacketJsonTest {
    private final ObjectMapper mapper = new ObjectMapper();

    @Test
    void registrationSerializesFieldsExpectedByServer() throws Exception {
        AgentRegistration registration = new AgentRegistration(
                "agent-1", "token-1", "host", "192.0.2.1", "00:11:22:33:44:55",
                "Windows 10", "Ethernet", 1000L, 1_790_000_000_000L);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(registration));

        assertEquals("REGISTER", json.get("type").asText());
        for (String field : new String[]{"agentId", "agentToken", "hostname", "ipAddress", "macAddress",
                "os", "nicName", "maxSpeed", "timestamp"}) {
            assertTrue(json.has(field), "missing JSON field " + field);
        }
        assertEquals(1000L, json.get("maxSpeed").asLong());
    }

    @Test
    void registrationOmitsUnknownLinkSpeed() throws Exception {
        AgentRegistration registration = new AgentRegistration(
                "agent-1", "token-1", "host", "192.0.2.1", null, "Linux", "eth0", null, 1L);

        JsonNode json = mapper.readTree(mapper.writeValueAsString(registration));

        assertFalse(json.has("maxSpeed"), "unknown speed must be omitted, not sent as 0");
        assertFalse(json.has("macAddress"));
    }

    @Test
    void metricNestsValuesAndOmitsUnmeasuredLatency() throws Exception {
        MetricDataPacket packet = new MetricDataPacket("agent-1", 1L,
                new MetricDataPacket.Metrics(2.5, 1.5, 100L, 50L, 3, 4, null, 100.0));

        JsonNode json = mapper.readTree(mapper.writeValueAsString(packet));

        assertEquals("METRICS", json.get("type").asText());
        JsonNode m = json.get("metrics");
        assertEquals(2.5, m.get("rxRate").asDouble());
        assertEquals(1.5, m.get("txRate").asDouble());
        assertEquals(3, m.get("rxPacketRate").asInt());
        assertEquals(100.0, m.get("packetLoss").asDouble());
        assertFalse(m.has("latency"), "latency is null when every ping failed");
    }
}
