package io.jobcopilot.resumeassistant.infrastructure.persistence.repository.admin;

import io.jobcopilot.resumeassistant.domain.admin.repository.AiUsageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
@RequiredArgsConstructor
public class AiUsageRepositoryImpl implements AiUsageRepository {

    private static final String COUNT_SQL = """
            SELECT (SELECT count(*) FROM messages WHERE role = 'USER')
                 + (SELECT count(*) FROM jobs)
                 + (SELECT count(*) FROM resume_versions)
            """;

    private final JdbcTemplate jdbcTemplate;

    @Override
    public long countAiRequests() {
        Long total = jdbcTemplate.queryForObject(COUNT_SQL, Long.class);
        return total == null ? 0 : total;
    }
}
