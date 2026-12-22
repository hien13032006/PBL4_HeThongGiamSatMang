package com.pbl4.network_server.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.MessagingException;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;

@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {

    @Override
    public void configureMessageBroker(MessageBrokerRegistry config) {
        config.enableSimpleBroker("/topic", "/queue");
        config.setApplicationDestinationPrefixes("/app");
        config.setUserDestinationPrefix("/user");
    }

    @Override
    public void registerStompEndpoints(StompEndpointRegistry registry) {
        // Không đặt setAllowedOriginPatterns("*"): mặc định chỉ trang cùng nguồn (chính Server này) được kết nối.
        // Nếu cho mọi nguồn, một website lạ mở trong cùng trình duyệt có thể dùng phiên đăng nhập của người dùng
        // để nghe trộm số liệu thời gian thực (Cross-Site WebSocket Hijacking).
        registry.addEndpoint("/ws-network-monitor")
                .withSockJS();
    }

    @Override
    public void configureClientInboundChannel(ChannelRegistration registration) {
        registration.interceptors(new ChannelInterceptor() {
            @Override
            public Message<?> preSend(Message<?> message, MessageChannel channel) {
                StompHeaderAccessor accessor = StompHeaderAccessor.wrap(message);
                StompCommand command = accessor.getCommand();
                if (command == null) return message;
                // Phải đăng nhập mới dùng được WebSocket
                if (command == StompCommand.CONNECT && accessor.getUser() == null) {
                    throw new MessagingException("Chưa đăng nhập");
                }
                // Chỉ cho đăng ký kênh riêng /user/queue/... (Server tự chuyển tới đúng người dùng).
                // Chặn đăng ký thẳng /queue/... hay /topic/... để không nghe được tin của người khác.
                if (command == StompCommand.SUBSCRIBE) {
                    String dest = accessor.getDestination();
                    if (dest == null || !dest.startsWith("/user/queue/")) {
                        throw new MessagingException("Không được đăng ký kênh " + dest);
                    }
                }
                // Trình duyệt không cần gửi tin lên Server qua WebSocket
                if (command == StompCommand.SEND) {
                    throw new MessagingException("Không hỗ trợ gửi tin");
                }
                return message;
            }
        });
    }
}
