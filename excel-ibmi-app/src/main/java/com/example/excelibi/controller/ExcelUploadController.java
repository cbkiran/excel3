package com.example.excelibi.controller;

import com.example.excelibi.model.UploadResult;
import com.example.excelibi.service.ExcelUploadService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;

/**
 * REST endpoints for Excel → IBM i DB2 upload.
 *
 * POST /api/excel/upload/row-by-row  — tolerates partial failures
 * POST /api/excel/upload/batch       — all-or-nothing transaction
 */
@RestController
@RequestMapping("/api/excel")
public class ExcelUploadController {

    private static final Logger log = LoggerFactory.getLogger(ExcelUploadController.class);

    private final ExcelUploadService uploadService;

    public ExcelUploadController(ExcelUploadService uploadService) {
        this.uploadService = uploadService;
    }

    /**
     * Row-by-row insert: each row is handled independently.
     * Failures are recorded but do not stop remaining rows.
     *
     * curl -F "file=@data.xlsx" http://localhost:8080/api/excel/upload/row-by-row
     */
    @PostMapping(
        value = "/upload/row-by-row",
        consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<UploadResult> uploadRowByRow(
            @RequestParam("file") MultipartFile file) {

        log.info("Received row-by-row upload request: {}", file.getOriginalFilename());
        try {
            UploadResult result = uploadService.processRowByRow(file);
            HttpStatus status = result.getFailureCount() == 0
                    ? HttpStatus.OK
                    : HttpStatus.MULTI_STATUS;
            return ResponseEntity.status(status).body(result);

        } catch (IllegalArgumentException e) {
            log.warn("Invalid request: {}", e.getMessage());
            return ResponseEntity.badRequest().body(
                    UploadResult.builder().message(e.getMessage()).build());
        } catch (IOException e) {
            log.error("Error reading Excel file", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
                    UploadResult.builder().message("Error reading Excel: " + e.getMessage()).build());
        }
    }

    /**
     * Batch insert: all rows validated first, then committed in one transaction.
     * Any validation failure or DB error rolls back the entire batch.
     *
     * curl -F "file=@data.xlsx" http://localhost:8080/api/excel/upload/batch
     */
    @PostMapping(
        value = "/upload/batch",
        consumes = MediaType.MULTIPART_FORM_DATA_VALUE,
        produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<UploadResult> uploadBatch(
            @RequestParam("file") MultipartFile file) {

        log.info("Received batch upload request: {}", file.getOriginalFilename());
        try {
            UploadResult result = uploadService.processBatch(file);
            HttpStatus status = result.getFailureCount() == 0
                    ? HttpStatus.OK
                    : HttpStatus.UNPROCESSABLE_ENTITY;
            return ResponseEntity.status(status).body(result);

        } catch (IllegalArgumentException e) {
            log.warn("Invalid request: {}", e.getMessage());
            return ResponseEntity.badRequest().body(
                    UploadResult.builder().message(e.getMessage()).build());
        } catch (IOException e) {
            log.error("Error reading Excel file", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
                    UploadResult.builder().message("Error reading Excel: " + e.getMessage()).build());
        }
    }

    /**
     * Simple health-check endpoint.
     */
    @GetMapping("/health")
    public ResponseEntity<String> health() {
        return ResponseEntity.ok("Excel → IBM i service is running.");
    }
}
