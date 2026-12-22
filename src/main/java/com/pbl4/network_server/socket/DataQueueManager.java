package com.pbl4.network_server.socket;

import com.pbl4.network_server.dto.MetricsMessageDto;
import org.springframework.stereotype.Component;

import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

// Lớp quản lý hàng đợi dữ liệu Metrics từ Agent, dùng cho Producer-Consumer Pattern.
// Hàng đợi được chia thành nhiều phân vùng theo agentId: mọi gói tin của CÙNG một Agent luôn vào
// cùng một phân vùng và được đúng 1 Consumer xử lý tuần tự (giữ thứ tự REGISTER -> METRICS và
// tránh 2 luồng cùng cập nhật một dòng trong bảng agents gây deadlock MySQL).
// Các Agent khác nhau vẫn được xử lý song song ở các phân vùng khác nhau.

@Component
public class DataQueueManager {

    public static final int PARTITIONS = 4;
    private static final int TOTAL_CAPACITY = 10000;

    @SuppressWarnings("unchecked")
    private final BlockingQueue<MetricsMessageDto>[] queues = new BlockingQueue[PARTITIONS];

    public DataQueueManager() {
        for (int i = 0; i < PARTITIONS; i++) {
            queues[i] = new ArrayBlockingQueue<>(TOTAL_CAPACITY / PARTITIONS);
        }
    }

    private static int partitionOf(MetricsMessageDto data) {
        String key = (data != null && data.getAgentId() != null) ? data.getAgentId() : "";
        return Math.floorMod(key.hashCode(), PARTITIONS);
    }

    public boolean putData(MetricsMessageDto data) {
        try {
            // Chờ tối đa 100ms nếu phân vùng đầy, không treo luồng Socket vô thời hạn
            boolean success = queues[partitionOf(data)].offer(data, 100, TimeUnit.MILLISECONDS);
            if (!success) {
                System.err.println("[CẢNH BÁO QUEUE] Hàng đợi dữ liệu bị đầy! Đã bỏ qua 1 gói tin từ Agent: "
                        + (data != null ? data.getAgentId() : "N/A"));
            }
            return success;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    // Consumer thứ `partition` gọi hàm này để lấy dữ liệu của phân vùng mình ra xử lý
    public MetricsMessageDto takeData(int partition) throws InterruptedException {
        return queues[partition].take(); // chờ nếu phân vùng đang trống
    }

    // Tổng số bản ghi đang nằm trong hàng đợi
    public int getQueueSize() {
        int n = 0;
        for (BlockingQueue<MetricsMessageDto> q : queues) n += q.size();
        return n;
    }
}
