package com.example.excelibi.service;

import com.example.excelibi.model.ExcelRow;
import com.example.excelibi.repository.IbmiDetailRepository;
import com.example.excelibi.repository.IbmiRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

/**
 * Owns the transaction boundary for dual-table inserts.
 *
 * Every public method is annotated @Transactional so that inserts to
 * MYLIB.MY_TABLE and MYLIB.MY_DETAIL either BOTH commit or BOTH roll back.
 *
 * Why a separate service?
 *   Spring's @Transactional works via proxy — a self-call within the same
 *   class bypasses the proxy and loses the transaction. Putting the
 *   @Transactional methods here, called from ExcelUploadService, ensures
 *   the proxy is always involved and the transaction is properly managed.
 */
@Service
public class IbmiTransactionService {

    private static final Logger log = LoggerFactory.getLogger(IbmiTransactionService.class);

    private final IbmiRepository       masterRepo;
    private final IbmiDetailRepository detailRepo;

    public IbmiTransactionService(IbmiRepository masterRepo,
                                  IbmiDetailRepository detailRepo) {
        this.masterRepo = masterRepo;
        this.detailRepo = detailRepo;
    }

    // -------------------------------------------------------
    // Chunk batch insert — both tables, one transaction
    // -------------------------------------------------------

    /**
     * Inserts a chunk of rows into MY_TABLE and MY_DETAIL in a single
     * transaction. If either batch fails the entire chunk is rolled back
     * for both tables — no partial state is ever committed.
     *
     * Execution order:
     *   1. Batch-insert all rows into MY_TABLE  (master)
     *   2. Batch-insert all rows into MY_DETAIL (detail)
     *
     * @param rows the chunk to insert
     * @return number of rows successfully written to each table
     */
    @Transactional
    public int insertBothTables(List<ExcelRow> rows) {
        log.debug("insertBothTables: chunk size={}", rows.size());

        int masterCount = masterRepo.insertBatch(rows);
        int detailCount = detailRepo.insertBatch(rows);

        if (masterCount != detailCount) {
            // Should not happen with a consistent data set; treat as error
            throw new IllegalStateException(
                    "Row count mismatch: MY_TABLE=" + masterCount +
                    ", MY_DETAIL=" + detailCount + ". Transaction will roll back.");
        }

        log.info("Dual-table batch committed: {} rows → MY_TABLE + MY_DETAIL", masterCount);
        return masterCount;
    }

    // -------------------------------------------------------
    // Single-row insert — both tables, one transaction
    // -------------------------------------------------------

    /**
     * Inserts a single row into both tables atomically.
     * Used as fallback when a batch chunk fails.
     *
     * @param row the row to insert
     */
    @Transactional
    public void insertBothTablesRow(ExcelRow row) {
        masterRepo.insert(row);
        detailRepo.insert(row);
        log.debug("Single-row dual insert committed: id={}", row.getId());
    }

    // -------------------------------------------------------
    // Existence check (read-only)
    // -------------------------------------------------------

    public boolean existsById(String id) {
        return masterRepo.existsById(id);
    }
}
