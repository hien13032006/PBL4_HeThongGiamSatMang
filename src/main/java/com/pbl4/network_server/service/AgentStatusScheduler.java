package com.pbl4.network_server.service;

import com.pbl4.network_server.entity.Agent;
import com.pbl4.network_server.repository.AgentRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Component
public class AgentStatusScheduler {

    @Autowired
    private AgentRepository agentRepository;

    @Autowired
    private AgentNotifier notifier;

    @Autowired
    private org.springframework.context.ApplicationEventPublisher eventPublisher;

    // Chạy định kỳ 5 giây 1 lần
    @Scheduled(fixedRate = 5000)
    @Transactional
    public void checkAgentStatus() {
        // Ngưỡng 10 giây không có dữ liệu/LastSeen sẽ coi là OFFLINE
        LocalDateTime threshold = LocalDateTime.now().minusSeconds(10);
        List<Agent> offlineAgents = agentRepository.findByStatusAndLastSeenBefore("ONLINE", threshold);

        for (Agent agent : offlineAgents) {
            agent.setStatus("OFFLINE");
            agent.setQualityStatus("NORMAL");
            agentRepository.save(agent);
            eventPublisher.publishEvent(new AgentNotifier.AgentOfflineEvent(agent.getAgentId()));
            System.out.println("[SCHEDULER] Agent " + agent.getAgentId() + " quá thời gian Heartbeat -> Chuyển OFFLINE.");

            // Chỉ báo cho chủ sở hữu (và SUPER_ADMIN)
            notifier.agentChanged(agent);
        }
    }
}
