package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.domain.admin.repository.AiUsageRepository;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Transactional;

import static org.assertj.core.api.Assertions.assertThat;

@Transactional
@DisplayName("AI request statistic")
class AiUsageIntegrationTest extends AbstractIntegrationTest {

    @Autowired
    private AiUsageRepository aiUsage;

    @Autowired
    private JdbcTemplate jdbc;

    @Test
    @DisplayName("Counts user chat messages, not assistant replies")
    void countsRequestsNotReplies() {
        // The generated test schema adds foreign keys production does not have; skip them for these rows.
        jdbc.execute("SET LOCAL session_replication_role = replica");
        long before = aiUsage.countAiRequests();
        jdbc.update("INSERT INTO messages (id, conversation_id, role, content, sequence, created_at) VALUES ('m1','c1','USER','hi',1, now())");
        jdbc.update("INSERT INTO messages (id, conversation_id, role, content, sequence, created_at) VALUES ('m2','c1','ASSISTANT','hello',2, now())");

        assertThat(aiUsage.countAiRequests() - before).isEqualTo(1);
    }
}
