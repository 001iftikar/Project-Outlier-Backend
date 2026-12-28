package com.iftikar.outlier.chat;

import org.springframework.context.annotation.*;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.server.*;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.web.socket.WebSocketHandler;
import org.springframework.web.socket.config.annotation.*;
import org.springframework.web.socket.server.HandshakeInterceptor;
import org.springframework.beans.factory.InitializingBean;
import javax.sql.DataSource;
import java.util.Map;

@Configuration
@EnableWebSocket
public class ChatConfig implements WebSocketConfigurer {
    private final ChatSocket socket;
    ChatConfig(ChatSocket socket) { this.socket = socket; }

    @Bean
    @DependsOn("entityManagerFactory")
    InitializingBean chatSchema(DataSource dataSource) {
        return () -> new ResourceDatabasePopulator(new ClassPathResource("chat.sql")).execute(dataSource);
    }

    @Override
    public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
        registry.addHandler(socket, "/api/v1/ws/chat").addInterceptors(new HandshakeInterceptor() {
            @Override
            public boolean beforeHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                           WebSocketHandler handler, Map<String,Object> attributes) {
                if (!(request instanceof ServletServerHttpRequest servlet) || request.getPrincipal() == null)
                    return false;
                Object expiry = servlet.getServletRequest().getAttribute("outlier.accessExpiresAt");
                if (!(expiry instanceof Long end) || end <= System.currentTimeMillis()) return false;
                attributes.put("expiresAt", end);
                return true;
            }

            @Override
            public void afterHandshake(ServerHttpRequest request, ServerHttpResponse response,
                                       WebSocketHandler handler, Exception exception) {}
        });
    }
}
