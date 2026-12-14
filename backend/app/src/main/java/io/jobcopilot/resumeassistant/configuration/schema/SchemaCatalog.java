package io.jobcopilot.resumeassistant.configuration.schema;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reads the public schema as a set of comparable lines, using catalog queries only.
 */
final class SchemaCatalog {

    private static final int MIGRATION_DIMENSION = 1536;
    private static final Pattern VECTOR_COLUMN = Pattern.compile("^(column \\S+) vector\\((\\d+)\\)(.*)$");
    // Depends on the embedding dimension, so a database may legitimately lack it. A differing
    // definition under the same name still counts as a mismatch.
    private static final String OPTIONAL_HNSW_INDEX = "index CREATE INDEX idx_job_vectors_embedding_hnsw "
            + "ON public.job_vectors USING hnsw (embedding vector_cosine_ops) WITH (m='16', ef_construction='64')";

    // PostgreSQL deparses "column IN (...)" on a varchar column differently once a pg_dump backup is
    // restored: the cast moves from the array onto each element. Both spell the same constraint.
    private static final String VARCHAR_LITERAL = "'(?:[^']|'')*'::character varying";
    private static final Pattern RESTORED_ARRAY = Pattern.compile(
            "ARRAY\\[(\\(" + VARCHAR_LITERAL + "\\)::text(?:, \\(" + VARCHAR_LITERAL + "\\)::text)*)]");
    private static final Pattern ELEMENT_CAST = Pattern.compile("\\((" + VARCHAR_LITERAL + ")\\)::text");

    private static final String SIGNATURE_SQL = """
            WITH ext AS (SELECT objid FROM pg_depend WHERE deptype = 'e'),
            rel AS (
                SELECT c.* FROM pg_class c JOIN pg_namespace n ON n.oid = c.relnamespace
                WHERE n.nspname = 'public' AND c.relname NOT IN ('flyway_schema_history')
                  AND c.relname NOT LIKE 'flyway\\_schema\\_history\\_%'
                  AND c.oid NOT IN (SELECT objid FROM ext)
            )
            SELECT 'relation ' || relname || ' ' || relkind::text
                       || CASE WHEN relrowsecurity THEN ' rls' ELSE '' END
              FROM rel WHERE relkind NOT IN ('i', 'I')
            UNION ALL
            SELECT 'column ' || r.relname || '.' || a.attname || ' ' || format_type(a.atttypid, a.atttypmod)
                       || CASE WHEN a.attnotnull THEN ' not null' ELSE '' END
                       || coalesce(' default ' || pg_get_expr(d.adbin, d.adrelid), '')
              FROM rel r
              JOIN pg_attribute a ON a.attrelid = r.oid AND a.attnum > 0 AND NOT a.attisdropped
              LEFT JOIN pg_attrdef d ON d.adrelid = r.oid AND d.adnum = a.attnum
             WHERE r.relkind IN ('r', 'p', 'v', 'm', 'f')
            UNION ALL
            SELECT 'constraint ' || r.relname || ' ' || c.conname || ' ' || pg_get_constraintdef(c.oid)
                       || CASE WHEN c.convalidated THEN '' ELSE ' (not validated)' END
              FROM rel r JOIN pg_constraint c ON c.conrelid = r.oid
            UNION ALL
            SELECT 'index ' || pg_get_indexdef(i.indexrelid)
                       || CASE WHEN i.indisvalid THEN '' ELSE ' (invalid)' END
              FROM rel r JOIN pg_index i ON i.indrelid = r.oid
            UNION ALL
            SELECT 'trigger ' || pg_get_triggerdef(t.oid) || ' ' || t.tgenabled::text
              FROM rel r JOIN pg_trigger t ON t.tgrelid = r.oid AND NOT t.tgisinternal
            UNION ALL
            SELECT 'function ' || p.proname || '(' || pg_get_function_identity_arguments(p.oid) || ') '
                       || regexp_replace(lower(p.prosrc), '\\s+', '', 'g')
              FROM pg_proc p JOIN pg_namespace n ON n.oid = p.pronamespace
             WHERE n.nspname = 'public' AND p.oid NOT IN (SELECT objid FROM ext)
            UNION ALL
            SELECT 'type ' || t.typname FROM pg_type t JOIN pg_namespace n ON n.oid = t.typnamespace
             WHERE n.nspname = 'public' AND t.typtype IN ('e', 'd', 'r') AND t.oid NOT IN (SELECT objid FROM ext)
            """;

    private SchemaCatalog() {
    }

    static Set<String> read(Connection connection, int embeddingDimension) throws SQLException {
        connection.setAutoCommit(false);
        try (Statement statement = connection.createStatement()) {
            // Catalog functions qualify names according to the search path.
            statement.execute("SET LOCAL search_path = public");
            Set<String> lines = new TreeSet<>();
            try (ResultSet rows = statement.executeQuery(SIGNATURE_SQL)) {
                while (rows.next()) {
                    lines.add(asOriginallyDeclared(rows.getString(1)));
                }
            }
            lines.remove(OPTIONAL_HNSW_INDEX);
            return normalizeDimension(lines, embeddingDimension);
        } finally {
            connection.rollback();
            connection.setAutoCommit(true);
        }
    }

    private static String asOriginallyDeclared(String line) {
        return RESTORED_ARRAY.matcher(line).replaceAll(array -> Matcher.quoteReplacement(
                "(ARRAY[" + ELEMENT_CAST.matcher(array.group(1)).replaceAll("$1") + "])::text[]"));
    }

    private static Set<String> normalizeDimension(Set<String> lines, int embeddingDimension) {
        Set<String> dimensions = lines.stream().map(VECTOR_COLUMN::matcher).filter(Matcher::matches)
                .map(matcher -> matcher.group(2)).collect(Collectors.toSet());
        boolean supported = dimensions.size() == 1
                && (dimensions.contains(String.valueOf(MIGRATION_DIMENSION))
                || dimensions.contains(String.valueOf(embeddingDimension)));
        if (!supported) {
            return lines;
        }
        return lines.stream().map(line -> VECTOR_COLUMN.matcher(line).replaceFirst("$1 vector(N)$3"))
                .collect(Collectors.toCollection(TreeSet::new));
    }
}
