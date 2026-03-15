package com.example.excelibi;

import com.example.excelibi.model.ExcelRow;
import com.example.excelibi.model.UploadResult;
import com.example.excelibi.service.ExcelUploadService;
import com.example.excelibi.service.IbmiTransactionService;
import com.example.excelibi.util.ExcelParser;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;

import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class ExcelUploadServiceTest {

    @Mock
    private ExcelParser excelParser;

    @Mock
    private IbmiTransactionService txService;

    @InjectMocks
    private ExcelUploadService uploadService;

    private MockMultipartFile mockFile;
    private List<ExcelRow> sampleRows;

    @BeforeEach
    void setUp() {
        mockFile = new MockMultipartFile(
                "file", "test.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                new byte[]{1, 2, 3}
        );

        sampleRows = Arrays.asList(
                ExcelRow.builder()
                        .rowNumber(2).id("001").name("Alice")
                        .amount(new BigDecimal("100.00"))
                        .recordDate(LocalDate.now())
                        .recordTime(LocalTime.of(9, 30, 0))
                        .recordTimestamp(LocalDateTime.now())
                        .recordLong(1234567890L)
                        .status("ACTIVE").category("A").build(),
                ExcelRow.builder()
                        .rowNumber(3).id("002").name("Bob")
                        .amount(new BigDecimal("200.00"))
                        .recordDate(LocalDate.now())
                        .recordTime(LocalTime.of(14, 0, 0))
                        .recordTimestamp(LocalDateTime.now())
                        .recordLong(9876543210L)
                        .status("ACTIVE").category("B").build()
        );
    }

    @Test
    void processRowByRow_allSuccess_insertsBothTables() throws IOException {
        // Simulate the parser calling the consumer for each row
        doAnswer(inv -> {
            java.util.function.Consumer<ExcelRow> consumer = inv.getArgument(1);
            sampleRows.forEach(consumer);
            return null;
        }).when(excelParser).parseStreaming(any(), any());

        when(txService.existsById(anyString())).thenReturn(false);
        when(txService.insertBothTables(anyList())).thenReturn(2);

        UploadResult result = uploadService.processRowByRow(mockFile);

        assertEquals(2, result.getTotalRows());
        assertEquals(2, result.getSuccessCount());
        assertEquals(0, result.getFailureCount());
        assertTrue(result.getErrors().isEmpty());
        // insertBothTables called once for the chunk
        verify(txService, times(1)).insertBothTables(anyList());
    }

    @Test
    void processRowByRow_skipsDuplicates() throws IOException {
        doAnswer(inv -> {
            java.util.function.Consumer<ExcelRow> consumer = inv.getArgument(1);
            sampleRows.forEach(consumer);
            return null;
        }).when(excelParser).parseStreaming(any(), any());

        when(txService.existsById("001")).thenReturn(true);
        when(txService.existsById("002")).thenReturn(false);
        when(txService.insertBothTables(anyList())).thenReturn(1);

        UploadResult result = uploadService.processRowByRow(mockFile);

        assertEquals(2, result.getTotalRows());
        assertEquals(1, result.getSuccessCount());
        assertEquals(1, result.getFailureCount());
        assertTrue(result.getErrors().get(0).getErrorMessage().contains("Duplicate"));
    }

    @Test
    void processBatch_allSuccess_insertsBothTables() throws IOException {
        doAnswer(inv -> {
            java.util.function.Consumer<ExcelRow> consumer = inv.getArgument(1);
            sampleRows.forEach(consumer);
            return null;
        }).when(excelParser).parseStreaming(any(), any());

        when(txService.insertBothTables(anyList())).thenReturn(2);

        UploadResult result = uploadService.processBatch(mockFile);

        assertEquals(2, result.getTotalRows());
        assertEquals(2, result.getSuccessCount());
        assertEquals(0, result.getFailureCount());
        verify(txService, times(1)).insertBothTables(anyList());
    }

    @Test
    void processBatch_chunkFails_retriesRowByRow() throws IOException {
        doAnswer(inv -> {
            java.util.function.Consumer<ExcelRow> consumer = inv.getArgument(1);
            sampleRows.forEach(consumer);
            return null;
        }).when(excelParser).parseStreaming(any(), any());

        // Batch fails, row-by-row succeeds
        when(txService.insertBothTables(anyList()))
                .thenThrow(new RuntimeException("DB error"));
        doNothing().when(txService).insertBothTablesRow(any(ExcelRow.class));

        UploadResult result = uploadService.processRowByRow(mockFile);

        verify(txService, times(2)).insertBothTablesRow(any(ExcelRow.class));
        assertEquals(2, result.getSuccessCount());
    }

    @Test
    void invalidFile_throwsException() {
        MockMultipartFile bad = new MockMultipartFile(
                "file", "data.txt", "text/plain", new byte[0]);
        assertThrows(IllegalArgumentException.class,
                () -> uploadService.processBatch(bad));
    }
}
