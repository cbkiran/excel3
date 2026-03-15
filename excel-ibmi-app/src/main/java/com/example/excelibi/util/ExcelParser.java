package com.example.excelibi.util;

import com.example.excelibi.model.ExcelRow;
import org.apache.poi.hssf.usermodel.HSSFWorkbook;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.ss.util.CellAddress;
import org.apache.poi.ss.util.CellReference;
import org.apache.poi.xssf.eventusermodel.XSSFSheetXMLHandler;
import org.apache.poi.xssf.eventusermodel.XSSFReader;
import org.apache.poi.xssf.model.SharedStringsTable;
import org.apache.poi.xssf.model.StylesTable;
import org.apache.poi.xssf.usermodel.XSSFComment;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.xml.sax.InputSource;
import org.xml.sax.XMLReader;
import org.xml.sax.helpers.XMLReaderFactory;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.function.Consumer;

/**
 * Memory-efficient Excel parser.
 *
 * .xlsx → Apache POI SAX streaming (XSSFSheetXMLHandler) — only one row
 *          in memory at a time; handles files with millions of rows.
 * .xls  → HSSFWorkbook (legacy binary format has no streaming API in POI).
 *
 * Column mapping (0-based index) — adjust to match your Excel layout:
 *   Col 0 → id
 *   Col 1 → name
 *   Col 2 → description
 *   Col 3 → amount
 *   Col 4 → recordDate      (DATE)
 *   Col 5 → recordTime      (TIME)
 *   Col 6 → recordTimestamp (TIMESTAMP)
 *   Col 7 → recordLong      (BIGINT)
 *   Col 8 → status
 *   Col 9 → category
 */
@Component
public class ExcelParser {

    private static final Logger log = LoggerFactory.getLogger(ExcelParser.class);

    @Value("${excel.header-row-index:0}")
    private int headerRowIndex;

    @Value("${excel.sheet-index:0}")
    private int sheetIndex;

    // -------------------------------------------------------
    // Column index constants — change these to match your file
    // -------------------------------------------------------
    private static final int COL_ID          = 0;
    private static final int COL_NAME        = 1;
    private static final int COL_DESCRIPTION = 2;
    private static final int COL_AMOUNT      = 3;
    private static final int COL_DATE        = 4;
    private static final int COL_TIME        = 5;
    private static final int COL_TIMESTAMP   = 6;
    private static final int COL_LONG        = 7;
    private static final int COL_STATUS      = 8;
    private static final int COL_CATEGORY    = 9;

    // -------------------------------------------------------
    // Public API
    // -------------------------------------------------------

    /**
     * Parses the uploaded Excel file into a list of ExcelRow objects.
     * Uses SAX streaming for .xlsx to keep heap usage constant regardless
     * of file size. Falls back to HSSFWorkbook for legacy .xls files.
     */
    public List<ExcelRow> parse(MultipartFile file) throws IOException {
        List<ExcelRow> rows = new ArrayList<>();
        parseStreaming(file, rows::add);
        log.info("Parsed {} data rows from '{}'", rows.size(), file.getOriginalFilename());
        return rows;
    }

    /**
     * Streaming variant — calls the consumer for each parsed row without
     * ever accumulating the full list in memory.
     * Use this from the service layer for very large files.
     */
    public void parseStreaming(MultipartFile file, Consumer<ExcelRow> rowConsumer) throws IOException {
        String filename = file.getOriginalFilename();
        if (filename != null && filename.toLowerCase().endsWith(".xls")) {
            parseXls(file, rowConsumer);
        } else {
            parseXlsxStreaming(file, rowConsumer);
        }
    }

    // -------------------------------------------------------
    // .xlsx — SAX streaming (constant memory)
    // -------------------------------------------------------

    private void parseXlsxStreaming(MultipartFile file, Consumer<ExcelRow> rowConsumer) throws IOException {
        // Write upload to a temp file so OPCPackage can random-access it
        // (avoids loading the whole InputStream into a byte array)
        File tempFile = File.createTempFile("excel-upload-", ".xlsx");
        try {
            try (FileOutputStream fos = new FileOutputStream(tempFile)) {
                byte[] buffer = new byte[8192];
                int read;
                try (InputStream is = file.getInputStream()) {
                    while ((read = is.read(buffer)) != -1) {
                        fos.write(buffer, 0, read);
                    }
                }
            }

            try (OPCPackage pkg = OPCPackage.open(tempFile)) {
                XSSFReader reader       = new XSSFReader(pkg);
                SharedStringsTable sst  = (SharedStringsTable) reader.getSharedStringsTable();
                StylesTable styles      = reader.getStylesTable();

                // Locate the requested sheet
                XSSFReader.SheetIterator sheets =
                        (XSSFReader.SheetIterator) reader.getSheetsData();
                int idx = 0;
                InputStream sheetStream = null;
                while (sheets.hasNext()) {
                    InputStream s = sheets.next();
                    if (idx == sheetIndex) { sheetStream = s; break; }
                    s.close();
                    idx++;
                }
                if (sheetStream == null) {
                    throw new IOException("Sheet index " + sheetIndex + " not found in workbook.");
                }

                StreamingSheetHandler handler =
                        new StreamingSheetHandler(sst, styles, headerRowIndex, rowConsumer);

                try {
                    XMLReader parser = XMLReaderFactory.createXMLReader();
                    parser.setContentHandler(
                            new XSSFSheetXMLHandler(styles, null, sst, handler, new DataFormatter(), false));
                    parser.parse(new InputSource(sheetStream));
                } catch (Exception e) {
                    throw new IOException("Error parsing sheet XML: " + e.getMessage(), e);
                } finally {
                    sheetStream.close();
                }
            } catch (IOException e) {
                throw e;
            } catch (Exception e) {
                throw new IOException("Error opening xlsx package: " + e.getMessage(), e);
            }
        } finally {
            if (!tempFile.delete()) {
                log.warn("Could not delete temp file: {}", tempFile.getAbsolutePath());
                tempFile.deleteOnExit();
            }
        }
    }

    // -------------------------------------------------------
    // SAX sheet handler — maps cell values to ExcelRow fields
    // -------------------------------------------------------

    private static class StreamingSheetHandler implements XSSFSheetXMLHandler.SheetContentsHandler {

        private final int headerRowIndex;
        private final Consumer<ExcelRow> rowConsumer;
        private final DataFormatter formatter = new DataFormatter();

        private String[] currentRowCells;
        private int currentRowNum = -1;

        StreamingSheetHandler(SharedStringsTable sst, StylesTable styles,
                               int headerRowIndex, Consumer<ExcelRow> rowConsumer) {
            this.headerRowIndex = headerRowIndex;
            this.rowConsumer    = rowConsumer;
        }

        @Override
        public void startRow(int rowNum) {
            currentRowNum   = rowNum;
            currentRowCells = new String[20]; // enough columns; expand if needed
        }

        @Override
        public void endRow(int rowNum) {
            // Skip header and any rows before data starts
            if (rowNum <= headerRowIndex) return;
            if (isBlank(currentRowCells)) return;

            try {
                ExcelRow row = buildRow(currentRowCells, rowNum + 1);
                rowConsumer.accept(row);
            } catch (Exception e) {
                throw new ExcelParseException(rowNum + 1, e.getMessage(), e);
            }
        }

        @Override
        public void cell(String cellReference, String formattedValue, XSSFComment comment) {
            if (formattedValue == null) return;
            int colIdx = new CellReference(cellReference).getCol();
            if (colIdx < currentRowCells.length) {
                currentRowCells[colIdx] = formattedValue.trim();
            }
        }

        @Override
        public void headerFooter(String text, boolean isHeader, String tagName) { /* unused */ }

        private boolean isBlank(String[] cells) {
            if (cells == null) return true;
            for (String c : cells) {
                if (c != null && !c.isEmpty()) return false;
            }
            return true;
        }

        private ExcelRow buildRow(String[] c, int rowNumber) {
            return ExcelRow.builder()
                    .rowNumber(rowNumber)
                    .id(cell(c, COL_ID))
                    .name(cell(c, COL_NAME))
                    .description(cell(c, COL_DESCRIPTION))
                    .amount(toDecimal(c, COL_AMOUNT, rowNumber))
                    .recordDate(toDate(c, COL_DATE, rowNumber))
                    .recordTime(toTime(c, COL_TIME, rowNumber))
                    .recordTimestamp(toTimestamp(c, COL_TIMESTAMP, rowNumber))
                    .recordLong(toLong(c, COL_LONG, rowNumber))
                    .status(cell(c, COL_STATUS))
                    .category(cell(c, COL_CATEGORY))
                    .build();
        }

        private String cell(String[] c, int idx) {
            return (idx < c.length && c[idx] != null && !c[idx].isEmpty()) ? c[idx] : null;
        }

        private BigDecimal toDecimal(String[] c, int idx, int rowNum) {
            String v = cell(c, idx);
            if (v == null) return null;
            try { return new BigDecimal(v.replaceAll("[^\\d.\\-]", "")); }
            catch (Exception e) { log.warn("Cannot parse decimal col {} row {}: {}", idx, rowNum, v); return null; }
        }

        private LocalDate toDate(String[] c, int idx, int rowNum) {
            String v = cell(c, idx);
            if (v == null) return null;
            try { return LocalDate.parse(v); }
            catch (Exception e) { log.warn("Cannot parse date col {} row {}: {}", idx, rowNum, v); return null; }
        }

        private LocalTime toTime(String[] c, int idx, int rowNum) {
            String v = cell(c, idx);
            if (v == null) return null;
            try { return LocalTime.parse(v); }
            catch (Exception e) { log.warn("Cannot parse time col {} row {}: {}", idx, rowNum, v); return null; }
        }

        private LocalDateTime toTimestamp(String[] c, int idx, int rowNum) {
            String v = cell(c, idx);
            if (v == null) return null;
            try { return LocalDateTime.parse(v.replace(" ", "T")); }
            catch (Exception e) { log.warn("Cannot parse timestamp col {} row {}: {}", idx, rowNum, v); return null; }
        }

        private Long toLong(String[] c, int idx, int rowNum) {
            String v = cell(c, idx);
            if (v == null) return null;
            try { return Long.parseLong(v.trim()); }
            catch (Exception e) { log.warn("Cannot parse long col {} row {}: {}", idx, rowNum, v); return null; }
        }
    }

    // -------------------------------------------------------
    // .xls — HSSFWorkbook (no streaming API available)
    // -------------------------------------------------------

    private void parseXls(MultipartFile file, Consumer<ExcelRow> rowConsumer) throws IOException {
        try (InputStream is = file.getInputStream();
             HSSFWorkbook workbook = new HSSFWorkbook(is)) {

            Sheet sheet = workbook.getSheetAt(sheetIndex);
            DataFormatter formatter  = new DataFormatter();
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();

            log.info("Parsing .xls sheet '{}', last row: {}", sheet.getSheetName(), sheet.getLastRowNum());

            for (int rowIdx = headerRowIndex + 1; rowIdx <= sheet.getLastRowNum(); rowIdx++) {
                Row row = sheet.getRow(rowIdx);
                if (row == null || isRowBlank(row)) continue;
                try {
                    rowConsumer.accept(mapXlsRow(row, formatter, evaluator, rowIdx + 1));
                } catch (ExcelParseException e) {
                    throw e;
                } catch (Exception e) {
                    throw new ExcelParseException(rowIdx + 1, e.getMessage(), e);
                }
            }
        }
    }

    private ExcelRow mapXlsRow(Row row, DataFormatter fmt, FormulaEvaluator eval, int rowNumber) {
        return ExcelRow.builder()
                .rowNumber(rowNumber)
                .id(xlsStr(row, COL_ID, fmt, eval))
                .name(xlsStr(row, COL_NAME, fmt, eval))
                .description(xlsStr(row, COL_DESCRIPTION, fmt, eval))
                .amount(xlsDecimal(row, COL_AMOUNT, eval))
                .recordDate(xlsDate(row, COL_DATE))
                .recordTime(xlsTime(row, COL_TIME))
                .recordTimestamp(xlsTimestamp(row, COL_TIMESTAMP))
                .recordLong(xlsLong(row, COL_LONG, eval))
                .status(xlsStr(row, COL_STATUS, fmt, eval))
                .category(xlsStr(row, COL_CATEGORY, fmt, eval))
                .build();
    }

    private String xlsStr(Row row, int col, DataFormatter fmt, FormulaEvaluator eval) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        String v = fmt.formatCellValue(cell, eval).trim();
        return v.isEmpty() ? null : v;
    }

    private BigDecimal xlsDecimal(Row row, int col, FormulaEvaluator eval) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        try {
            CellValue cv = eval.evaluate(cell);
            if (cv == null) return null;
            return cv.getCellType() == CellType.NUMERIC
                    ? BigDecimal.valueOf(cv.getNumberValue())
                    : new BigDecimal(cv.getStringValue().replaceAll("[^\\d.\\-]", ""));
        } catch (Exception e) { return null; }
    }

    private LocalDate xlsDate(Row row, int col) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        try {
            if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                Date d = cell.getDateCellValue();
                return d.toInstant().atZone(ZoneId.systemDefault()).toLocalDate();
            }
            return LocalDate.parse(cell.getStringCellValue().trim());
        } catch (Exception e) { return null; }
    }

    private LocalTime xlsTime(Row row, int col) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        try {
            if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                Date d = cell.getDateCellValue();
                return d.toInstant().atZone(ZoneId.systemDefault()).toLocalTime();
            }
            return LocalTime.parse(cell.getStringCellValue().trim());
        } catch (Exception e) { return null; }
    }

    private LocalDateTime xlsTimestamp(Row row, int col) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        try {
            if (cell.getCellType() == CellType.NUMERIC && DateUtil.isCellDateFormatted(cell)) {
                Date d = cell.getDateCellValue();
                return d.toInstant().atZone(ZoneId.systemDefault()).toLocalDateTime();
            }
            return LocalDateTime.parse(cell.getStringCellValue().trim().replace(" ", "T"));
        } catch (Exception e) { return null; }
    }

    private Long xlsLong(Row row, int col, FormulaEvaluator eval) {
        Cell cell = row.getCell(col, Row.MissingCellPolicy.RETURN_BLANK_AS_NULL);
        if (cell == null) return null;
        try {
            CellValue cv = eval.evaluate(cell);
            if (cv == null) return null;
            return cv.getCellType() == CellType.NUMERIC
                    ? (long) cv.getNumberValue()
                    : Long.parseLong(cv.getStringValue().trim());
        } catch (Exception e) { return null; }
    }

    private boolean isRowBlank(Row row) {
        for (Cell cell : row) {
            if (cell != null && cell.getCellType() != CellType.BLANK) return false;
        }
        return true;
    }

    // -------------------------------------------------------
    // Custom exception
    // -------------------------------------------------------

    public static class ExcelParseException extends RuntimeException {
        private final int rowNumber;

        public ExcelParseException(int rowNumber, String message, Throwable cause) {
            super(message, cause);
            this.rowNumber = rowNumber;
        }

        public int getRowNumber() { return rowNumber; }
    }
}
