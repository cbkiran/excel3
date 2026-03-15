package com.example.excelibi.repository;

import com.example.excelibi.model.ExcelRow;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Date;
import java.sql.Time;
import java.sql.Timestamp;
import java.util.List;

/**
 * Inserts into TABLE 2 — MYLIB.MY_DETAIL (detail / transactional records).
 *
 * ID is a foreign key referencing MYLIB.MY_TABLE.ID.
 *
 * This repository is NOT annotated with @Transactional here.
 * Transaction boundaries are controlled by IbmiTransactionService,
 * which wraps inserts to BOTH tables in a single @Transactional method.
 *
 * DB2 column types:
 *   ID               VARCHAR / CHAR  (FK → MY_TABLE.ID)
 *   AMOUNT           DECIMAL
 *   RECORD_DATE      DATE
 *   RECORD_TIME      TIME
 *   RECORD_TIMESTAMP TIMESTAMP
 *   RECORD_LONG      BIGINT
 */
@Repository
public class IbmiDetailRepository {

    private static final Logger log = LoggerFactory.getLogger(IbmiDetailRepository.class);

    private static final String INSERT_SQL =
            "INSERT INTO MYLIB.MY_DETAIL " +
            "  (ID, AMOUNT, RECORD_DATE, RECORD_TIME, RECORD_TIMESTAMP, RECORD_LONG) " +
            "VALUES " +
            "  (:id, :amount, :recordDate, :recordTime, :recordTimestamp, :recordLong)";

    private final NamedParameterJdbcTemplate namedJdbc;

    public IbmiDetailRepository(JdbcTemplate jdbcTemplate) {
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbcTemplate);
    }

    /** Single-row insert (used in fallback retry). */
    public int insert(ExcelRow row) {
        log.debug("MY_DETAIL insert row {}: id={}", row.getRowNumber(), row.getId());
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
        log.debug("MY_DETAIL batch inserted {} rows", total);
        return total;
    }

    private MapSqlParameterSource params(ExcelRow row) {
        MapSqlParameterSource p = new MapSqlParameterSource();
        p.addValue("id",              row.getId());
        p.addValue("amount",          row.getAmount());
        p.addValue("recordDate",      row.getRecordDate() != null
                                      ? Date.valueOf(row.getRecordDate()) : null);
        p.addValue("recordTime",      row.getRecordTime() != null
                                      ? Time.valueOf(row.getRecordTime()) : null);
        p.addValue("recordTimestamp", row.getRecordTimestamp() != null
                                      ? Timestamp.valueOf(row.getRecordTimestamp()) : null);
        p.addValue("recordLong",      row.getRecordLong());
        return p;
    }
}
