package io.jobcopilot.resumeassistant.integration;

import io.jobcopilot.resumeassistant.application.admin.AdminUserInitializer;
import io.jobcopilot.resumeassistant.domain.embedding.valueobject.VectorStatus;
import io.jobcopilot.resumeassistant.infrastructure.config.EmbeddingProperties;
import io.jobcopilot.resumeassistant.infrastructure.persistence.entity.embedding.JobVectorJpaEntity;
import io.jobcopilot.resumeassistant.infrastructure.persistence.repository.embedding.JobVectorJpaRepository;
import jakarta.persistence.EntityManager;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Hibernate 向量持久化与最近邻查询集成测试（真实 PostgreSQL/pgvector）
 * Hibernate vector persistence and nearest-neighbor integration test (real PostgreSQL/pgvector)
 */
@Transactional
@TestPropertySource(properties = "spring.jpa.hibernate.ddl-auto=none")
@DisplayName("Hibernate Vector Integration Tests")
class HibernateVectorIntegrationTest extends AbstractIntegrationTest {

    private static final String MATCH_JOB_ID = "job-vector-match";
    private static final String NON_MATCH_JOB_ID = "job-vector-non-match";

    // This test creates only the vector table, so the administrator seed would hit a missing users table.
    @MockitoBean
    private AdminUserInitializer adminUserInitializer;

    @Autowired
    private JobVectorJpaRepository repository;

    @Autowired
    private EmbeddingProperties embeddingProperties;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    /**
     * 仅测试环境：Hibernate 6.6 的 create-drop 会为 @Column(length) 生成非法的 vector($l)，
     * 因此关闭 DDL 生成，按生产 Flyway 的列定义在测试事务内建表，随事务回滚。
     */
    @BeforeEach
    void createVectorSchema() {
        jdbcTemplate.execute("CREATE EXTENSION IF NOT EXISTS vector");
        jdbcTemplate.execute("DROP TABLE job_vectors");
        jdbcTemplate.execute("""
                CREATE TABLE job_vectors (
                    id VARCHAR(64) PRIMARY KEY,
                    job_id VARCHAR(64) NOT NULL,
                    embedding vector(%d),
                    status VARCHAR(32) NOT NULL,
                    error_message TEXT,
                    title TEXT,
                    description TEXT,
                    requirements jsonb,
                    raw_content TEXT,
                    source_file VARCHAR(255),
                    model_version VARCHAR(50),
                    created_at TIMESTAMP NOT NULL,
                    updated_at TIMESTAMP NOT NULL
                )
                """.formatted(embeddingProperties.getDimension()));
    }

    @Test
    @DisplayName("Should persist float[] vectors through the real repository and read them back")
    void shouldPersistAndReadBackVectors() {
        int dimension = embeddingProperties.getDimension();
        float[] matchVector = unitVector(dimension, 0);
        float[] nonMatchVector = unitVector(dimension, 1);

        saveNonMatchThenMatch(matchVector, nonMatchVector);

        JobVectorJpaEntity loadedMatch = repository.findByJobId(MATCH_JOB_ID).orElseThrow();
        JobVectorJpaEntity loadedNonMatch = repository.findByJobId(NON_MATCH_JOB_ID).orElseThrow();
        assertThat(loadedMatch.getEmbedding()).containsExactly(matchVector);
        assertThat(loadedNonMatch.getEmbedding()).containsExactly(nonMatchVector);
    }

    @Test
    @DisplayName("Should rank nearest neighbors by cosine distance via the real repository query")
    void shouldFindNearestNeighbors() {
        int dimension = embeddingProperties.getDimension();
        float[] matchVector = unitVector(dimension, 0);
        float[] nonMatchVector = unitVector(dimension, 1);

        saveNonMatchThenMatch(matchVector, nonMatchVector);

        List<Object[]> rows = repository.findNearestNeighbors(toVectorLiteral(matchVector), 2);

        assertThat(rows).extracting(row -> (String) row[0])
                .containsExactly(MATCH_JOB_ID, NON_MATCH_JOB_ID);
        assertThat(((Number) rows.get(0)[5]).doubleValue()).isCloseTo(1.0, Offset.offset(1e-6));
        assertThat(((Number) rows.get(1)[5]).doubleValue()).isCloseTo(0.0, Offset.offset(1e-6));
    }

    private void saveNonMatchThenMatch(float[] matchVector, float[] nonMatchVector) {
        // 先保存非匹配项，再保存匹配项，避免结果顺序偶然等于插入顺序
        repository.save(completedJob("vec-non-match", NON_MATCH_JOB_ID, nonMatchVector));
        repository.save(completedJob("vec-match", MATCH_JOB_ID, matchVector));
        entityManager.flush();
        entityManager.clear();
    }

    private static JobVectorJpaEntity completedJob(String id, String jobId, float[] embedding) {
        return JobVectorJpaEntity.builder()
                .id(id)
                .jobId(jobId)
                .embedding(embedding)
                .status(VectorStatus.COMPLETED)
                .title("title-" + jobId)
                .description("description-" + jobId)
                .requirements(List.of("requirement-" + jobId))
                .rawContent("raw-" + jobId)
                .build();
    }

    private static float[] unitVector(int dimension, int axis) {
        float[] vector = new float[dimension];
        vector[axis] = 1.0f;
        return vector;
    }

    private static String toVectorLiteral(float[] vector) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < vector.length; i++) {
            if (i > 0) {
                sb.append(',');
            }
            sb.append(vector[i]);
        }
        return sb.append(']').toString();
    }
}
