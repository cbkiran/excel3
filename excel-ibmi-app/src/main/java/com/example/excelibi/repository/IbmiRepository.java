package com.example.excelibi.repository;

import com.example.excelibi.model.ExcelRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Inserts into TABLE 1 — MYLIB.MY_TABLE (master / header records).
 *
 * This repository is NOT annotated with @Transactional here.
 * Transaction boundaries are controlled by IbmiTransactionService,
 * which wraps inserts to BOTH tables in a single @Transactional method.
 *
 * DB2 column types for this table:
 *   ID          VARCHAR / CHAR
 *   NAME        VARCHAR
 *   DESCRIPTION VARCHAR
 *   STATUS      VARCHAR / CHAR
 *   CATEGORY    VARCHAR / CHAR
 */
@Repository
public class IbmiRepository {

    private static final Logger log = LoggerFactory.getLogger(IbmiRepository.class);

    private static final String INSERT_SQL =
            "INSERT INTO MYLIB.MY_TABLE " +
            "  (ID, NAME, DESCRIPTION, STATUS, CATEGORY) " +
            "VALUES " +
            "  (:id, :name, :description, :status, :category)";

    private static final String EXISTS_SQL =
            "SELECT COUNT(*) FROM MYLIB.MY_TABLE WHERE ID = ?";

    private final NamedParameterJdbcTemplate namedJdbc;
    private final JdbcTemplate jdbc;

    public IbmiRepository(JdbcTemplate jdbcTemplate) {
        this.jdbc       = jdbcTemplate;
        this.namedJdbc  = new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    /** Single-row insert (used in fallback retry). */
    public int insert(ExcelRow row) {
        log.debug("MY_TABLE insert row {}: id={}", row.getRowNumber(), row.getId());
        return namedJdbc.update(INSERT_SQL, params(row));
    }

    /** Batch insert for a chunk of rows. */
    public int insertBatch(List<ExcelRow> rows) {
        MapSqlParameterSource[] batch = rows.stream()
                .map(this::params)
                .toArray(MapSqlParameterSource[]::new);
        int[] results = namedJdbc.batchUpdate(INSERT_SQL, batch);
        int total = 0;
        for (int r : results) total += r;
        log.debug("MY_TABLE batch inserted {} rows", total);
        return total;
    }

    public boolean existsById(String id) {
        Integer count = jdbc.queryForObject(EXISTS_SQL, Integer.class, id);
        return count != null && count > 0;
    }

    private MapSqlParameterSource params(ExcelRow row) {
        MapSqlParameterSource p = new MapSqlParameterSource();
        p.addValue("id",          row.getId());
        p.addValue("name",        row.getName());
        p.addValue("description", row.getDescription());
        p.addValue("status",      row.getStatus());
        p.addValue("category",    row.getCategory());
        return p;
    }
}
