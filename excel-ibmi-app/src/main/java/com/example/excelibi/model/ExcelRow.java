package com.example.excelibi.model;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;

/**
 * Represents a single row read from the Excel file.
 *
 * Fields are split into two logical groups that map to two DB2 tables:
 *
 *   TABLE 1 — MYLIB.MY_TABLE  (master / header data)
 *   TABLE 2 — MYLIB.MY_DETAIL (detail / transactional data)
 *
 * Both inserts happen atomically in the same transaction per chunk.
 * ID is the shared key linking the two tables.
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class ExcelRow {

    // -------------------------------------------------------
    // TABLE 1 — MYLIB.MY_TABLE  (master record)
    // Excel cols A–E
    // -------------------------------------------------------
    /** Shared PK / FK linking MY_TABLE and MY_DETAIL. */
    private String id;
    private String name;
    private String description;
    private String status;
    private String category;

    // -------------------------------------------------------
    // TABLE 2 — MYLIB.MY_DETAIL (detail record)
    // Excel cols F–J
    // -------------------------------------------------------
    private BigDecimal amount;

    /** Maps to DB2 DATE column (YYYY-MM-DD). */
    private LocalDate recordDate;

    /** Maps to DB2 TIME column (HH:MM:SS). */
    private LocalTime recordTime;

    /** Maps to DB2 TIMESTAMP column (YYYY-MM-DD HH:MM:SS.ffffff). */
    private LocalDateTime recordTimestamp;

    /** Maps to DB2 BIGINT column. */
    private Long recordLong;

    // Row number in Excel (for error reporting — never persisted)
    private int rowNumber;
}
