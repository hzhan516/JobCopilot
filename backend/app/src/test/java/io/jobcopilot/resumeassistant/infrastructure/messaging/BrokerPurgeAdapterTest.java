package io.jobcopilot.resumeassistant.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import com.rabbitmq.client.Envelope;
import com.rabbitmq.client.GetResponse;
import io.jobcopilot.resumeassistant.infrastructure.messaging.config.RabbitMqConfig;
import io.jobcopilot.resumeassistant.infrastructure.messaging.publisher.BrokerPurgeAdapter;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.QueueInformation;
import org.springframework.amqp.rabbit.core.ChannelCallback;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class BrokerPurgeAdapterTest {

    private final Channel channel = mock(Channel.class);
    private final Channel cleanup = mock(Channel.class);
    private final AmqpAdmin admin = mock(AmqpAdmin.class);
    private final RabbitTemplate template = mock(RabbitTemplate.class);
    private final BrokerPurgeAdapter adapter = new BrokerPurgeAdapter(template, admin, new ObjectMapper());

    BrokerPurgeAdapterTest() throws Exception {
        when(template.execute(any())).thenAnswer(call -> call.<ChannelCallback<Object>>getArgument(0)
                .doInRabbit(channel)).thenAnswer(call -> call.<ChannelCallback<Object>>getArgument(0)
                .doInRabbit(cleanup));
        when(channel.isOpen()).thenReturn(true);
    }

    @Test
    @DisplayName("A queue is read to its end, not only to the count taken beforehand")
    void readsPastTheCountedMessages() throws Exception {
        String queue = RabbitMqConfig.QUEUE_REQ_JOB_PARSE;
        when(admin.getQueueInfo(queue)).thenReturn(new QueueInformation(queue, 1, 0));
        // A delivery requeued by a consumer during the pass pushes the last message past the count.
        when(channel.basicGet(queue, false)).thenReturn(message(1, "other"), message(2, "mine"), null);

        assertThat(adapter.removeMessagesNaming(Set.of("mine"))).isEqualTo(1);
        verify(channel).basicAck(2, false);
    }

    @Test
    @DisplayName("The sweep lock is given back even when the sweeping channel broke")
    void releasesTheLockAfterAChannelError() throws Exception {
        String queue = RabbitMqConfig.QUEUE_REQ_JOB_PARSE;
        when(admin.getQueueInfo(queue)).thenReturn(new QueueInformation(queue, 1, 0));
        when(channel.basicGet(anyString(), anyBoolean())).thenThrow(new IOException("channel broke"));
        when(channel.isOpen()).thenReturn(false);

        assertThatThrownBy(() -> adapter.removeMessagesNaming(Set.of("mine"))).isInstanceOf(Exception.class);
        verify(cleanup).queueDelete("purge.queue-sweep");
    }

    private static GetResponse message(long tag, String owner) {
        return new GetResponse(new Envelope(tag, false, "", ""), null,
                ("{\"userId\":\"" + owner + "\"}").getBytes(StandardCharsets.UTF_8), 0);
    }
}
