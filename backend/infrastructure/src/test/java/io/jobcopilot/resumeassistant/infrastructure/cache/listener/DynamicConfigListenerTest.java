package io.jobcopilot.resumeassistant.infrastructure.cache.listener;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.jobcopilot.resumeassistant.infrastructure.cache.config.DynamicConfigCache;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.Message;

import java.nio.charset.StandardCharsets;

import static org.mockito.Mockito.*;

/**
 * DynamicConfigListener 单元测试 / Unit tests for DynamicConfigListener.
 */
@ExtendWith(MockitoExtension.class)
@DisplayName("Dynamic Config Listener Tests")
class DynamicConfigListenerTest {

    @Mock
    private DynamicConfigCache cache;

    private DynamicConfigListener listener;

    @BeforeEach
    void setUp() {
        listener = new DynamicConfigListener(cache, new ObjectMapper());
    }

    @Test
    @DisplayName("Should invalidate the notified key without reading its value")
    void shouldInvalidateNotifiedKey() {
        listener.onMessage(messageOf("{\"key\": \"chat.compactThreshold\"}"), null);

        verify(cache).invalidate("chat.compactThreshold");
        verifyNoMoreInteractions(cache);
    }

    @Test
    @DisplayName("Should ignore invalid JSON message")
    void shouldIgnoreInvalidJsonMessage() {
        listener.onMessage(messageOf("not-json"), null);

        verifyNoInteractions(cache);
    }

    @Test
    @DisplayName("Should ignore message with blank key")
    void shouldIgnoreMessageWithBlankKey() {
        listener.onMessage(messageOf("{\"key\": \" \"}"), null);

        verifyNoInteractions(cache);
    }

    private Message messageOf(String body) {
        byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
        return new Message() {
            @Override
            public byte[] getBody() {
                return bytes;
            }

            @Override
            public byte[] getChannel() {
                return "config:changed".getBytes(StandardCharsets.UTF_8);
            }
        };
    }
}
