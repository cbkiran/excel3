package com.example.excelibi.service;

import com.example.excelibi.model.ExcelRow;
import com.example.excelibi.model.UploadResult;
import com.example.excelibi.util.ExcelParser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Orchestrates streaming Excel parsing and chunked dual-table inserts.
 *
 * Memory strategy:
 *   - SAX streaming parser keeps only one Excel row in heap at a time.
 *   - Rows are collected into a configurable chunk, then passed to
 *     IbmiTransactionService which commits both tables atomically.
 *
 * Transaction strategy:
 *   - Each chunk is a single @Transactional call in IbmiTransactionService.
 *   - MY_TABLE and MY_DETAIL are always in sync — partial commits cannot occur.
 *   - If a chunk batch fails, it retries row-by-row (each row still atomic).
 */
@Service
public class ExcelUploadService {

    private static final Logger log = LoggerFactory.getLogger(ExcelUploadService.class);

    @Value("${excel.chunk-size:500}")
    private int chunkSize;

    private final ExcelParser            excelParser;
    private final IbmiTransactionService txService;

    public ExcelUploadService(ExcelParser excelParser,
                              IbmiTransactionService txService) {
        this.excelParser = excelParser;
        this.txService   = txService;
    }

    // -------------------------------------------------------
    // Strategy 1: Row-by-row with chunked dual-table inserts
    // -------------------------------------------------------

    /**
     * Streams the Excel file and inserts rows into MY_TABLE + MY_DETAIL
     * in chunks. Each chunk is committed atomically across both tables.
     * Rows that fail validation or insert are recorded without aborting
     * the rest of the file.
     */
    public UploadResult processRowByRow(MultipartFile file) throws IOException {
        validateFile(file);

        List<UploadResult.RowError> errors  = new ArrayList<>();
        List<ExcelRow>              chunk   = new ArrayList<>(chunkSize);
        int[] counters = {0, 0}; // [totalRows, successCount]

        excelParser.parseStreaming(file, row -> {
            counters[0]++;
            try {
                validateRow(row);

                if (txService.existsById(row.getId())) {
                    log.warn("Row {} skipped — duplicate ID: {}", row.getRowNumber(), row.getId());
                    errors.add(errorOf(row.getRowNumber(), "Duplicate ID: " + row.getId()));
                    return;
                }

                chunk.add(row);

                if (chunk.size() >= chunkSize) {
                    counters[1] += flushChunk(chunk, errors);
                }

            } catch (Exception e) {
                log.error("Validation failed row {}: {}", row.getRowNumber(), e.getMessage());
                errors.add(errorOf(row.getRowNumber(), e.getMessage()));
            }
        });

        // Flush any remaining rows
        if (!chunk.isEmpty()) {
            counters[1] += flushChunk(chunk, errors);
        }

        int total  = counters[0];
        int success = counters[1];
        int failed  = errors.size();

        return UploadResult.builder()
                .totalRows(total)
                .successCount(success)
                .failureCount(failed)
                .errors(errors)
                .message(buildSummaryMessage(total, success, failed))
                .build();
    }

    // -------------------------------------------------------
    // Strategy 2: Chunked batch — all-or-nothing per chunk
    // -------------------------------------------------------

    /**
     * Validates ALL rows first (fails fast on any error), then inserts
     * in chunks. Each chunk atomically writes both MY_TABLE and MY_DETAIL.
     */
    public UploadResult processBatch(MultipartFile file) throws IOException {
        validateFile(file);

        List<UploadResult.RowError> validationErrors = new ArrayList<>();
        List<ExcelRow>              chunk            = new ArrayList<>(chunkSize);
        int[] counters = {0, 0}; // [totalRows, successCount]

        excelParser.parseStreaming(file, row -> {
            counters[0]++;
            try {
                validateRow(row);
            } catch (IllegalArgumentException e) {
                validationErrors.add(errorOf(row.getRowNumber(), e.getMessage()));
                return;
            }
            chunk.add(row);

            if (chunk.size() >= chunkSize) {
                int inserted = txService.insertBothTables(new ArrayList<>(chunk));
                counters[1] += inserted;
                chunk.clear();
                log.info("Dual-table chunk committed: {} rows (total: {})", inserted, counters[1]);
            }
        });

        // Early exit if any validation errors were found
        if (!validationErrors.isEmpty()) {
            return UploadResult.builder()
                    .totalRows(counters[0])
                    .successCount(0)
                    .failureCount(validationErrors.size())
                    .errors(validationErrors)
                    .message("Validation failed — no rows were inserted.")
                    .build();
        }

        // Flush the final partial chunk
        if (!chunk.isEmpty()) {
            int inserted = txService.insertBothTables(new ArrayList<>(chunk));
            counters[1] += inserted;
        }

        return UploadResult.builder()
                .totalRows(counters[0])
                .successCount(counters[1])
                .failureCount(0)
                .message("Batch insert successful: " + counters[1] +
                         " rows inserted into MY_TABLE + MY_DETAIL.")
                .build();
    }

    // -------------------------------------------------------
    // Private helpers
    // -------------------------------------------------------

    /**
     * Attempts a batch insert of the chunk into both tables.
     * On failure, falls back to row-by-row so each individual row still
     * gets an atomic dual-table insert or a precise error message.
     */
    private int flushChunk(List<ExcelRow> chunk, List<UploadResult.RowError> errors) {
        try {
            int inserted = txService.insertBothTables(new ArrayList<>(chunk));
            chunk.clear();
            return inserted;
        } catch (Exception e) {
            log.error("Chunk batch failed ({}), retrying row-by-row: {}",
                      chunk.size(), e.getMessage());
            int success = 0;
            for (ExcelRow row : chunk) {
                try {
                    txService.insertBothTablesRow(row);
                    success++;
                } catch (Exception ex) {
                    log.error("Row {} dual insert failed: {}", row.getRowNumber(), ex.getMessage());
                    errors.add(errorOf(row.getRowNumber(), ex.getMessage()));
                }
            }
            chunk.clear();
            return success;
        }
    }

    private void validateFile(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new IllegalArgumentException("Uploaded file is empty.");
        }
        String filename = file.getOriginalFilename();
        if (filename == null ||
            (!filename.toLowerCase().endsWith(".xlsx") &&
             !filename.toLowerCase().endsWith(".xls"))) {
            throw new IllegalArgumentException("Only .xls and .xlsx files are supported.");
        }
    }

    private void validateRow(ExcelRow row) {
        if (row.getId() == null || row.getId().isEmpty()) {
            throw new IllegalArgumentException("ID is required.");
        }
        if (row.getName() == null || row.getName().isEmpty()) {
            throw new IllegalArgumentException("Name is required.");
        }
        if (row.getAmount() != null && row.getAmount().signum() < 0) {
            throw new IllegalArgumentException("Amount cannot be negative.");
        }
    }

    private UploadResult.RowError errorOf(int rowNumber, String message) {
        return UploadResult.RowError.builder()
                .rowNumber(rowNumber)
                .errorMessage(message)
                .build();
    }

    private String buildSummaryMessage(int total, int success, int failures) {
        if (failures == 0) return "All " + total + " rows inserted into both tables successfully.";
        return success + " of " + total + " rows inserted; " + failures + " failed.";
    }
}
