# Excel → IBM i DB2 Spring Boot Application

Reads `.xls` / `.xlsx` files and bulk-inserts rows into an IBM i (AS/400) DB2 table via JDBC.

## Stack
| Technology | Version |
|---|---|
| Java | 1.8 |
| Spring Boot | 2.7.18 |
| Apache POI | 5.2.5 |
| JT400 (IBM i JDBC) | 20.0.0 |
| HikariCP | bundled with Spring Boot 2.7 |

---

## 1. IBM i JDBC Driver Setup

The JT400 driver (`jt400.jar`) is not in Maven Central and must be installed locally:

```bash
# Download from: https://sourceforge.net/projects/jt400/
mvn install:install-file \
  -Dfile=/path/to/jt400.jar \
  -DgroupId=net.sf.jt400 \
  -DartifactId=jt400 \
  -Dversion=20.0.0 \
  -Dpackaging=jar
```

Alternatively, use the open-source [jtopenlite](https://github.com/IBM/JTOpen) or IBM's official driver.

---

## 2. Configuration

Edit `src/main/resources/application.properties`:

```properties
spring.datasource.url=jdbc:as400://192.168.1.100/MYLIB;naming=system;errors=full
spring.datasource.username=MYUSER
spring.datasource.password=MYPASSWORD
```

### JDBC URL parameters
| Parameter | Description |
|---|---|
| `naming=system` | Use AS/400-style library/table naming (`MYLIB/MYTABLE`) |
| `naming=sql` | Use SQL-style schema.table naming (`MYLIB.MYTABLE`) |
| `errors=full` | Return full error messages |
| `date format=iso` | `YYYY-MM-DD` date format |
| `secure=true` | Enable TLS (requires SSL cert on IBM i) |

---

## 3. Customise the Column Mapping

### Excel columns → Java fields
Edit `ExcelParser.java` constants:

```java
private static final int COL_ID          = 0;  // Column A
private static final int COL_NAME        = 1;  // Column B
private static final int COL_DESCRIPTION = 2;  // Column C
private static final int COL_AMOUNT      = 3;  // Column D
private static final int COL_DATE        = 4;  // Column E  → LocalDate      (DATE)
private static final int COL_TIME        = 5;  // Column F  → LocalTime      (TIME)
private static final int COL_TIMESTAMP   = 6;  // Column G  → LocalDateTime  (TIMESTAMP)
private static final int COL_LONG        = 7;  // Column H  → Long           (BIGINT)
private static final int COL_STATUS      = 8;  // Column I
private static final int COL_CATEGORY    = 9;  // Column J
```

#### Excel cell format tips
| Java type | Recommended Excel format | Fallback string format |
|---|---|---|
| `LocalDate` | Date cell (`YYYY-MM-DD`) | `"2024-06-15"` |
| `LocalTime` | Time cell (`HH:MM:SS`) | `"14:30:00"` |
| `LocalDateTime` | Date+Time cell | `"2024-06-15 14:30:00"` |
| `Long` | Number cell (no decimals) | `"1234567890"` |

### Java fields → DB2 columns
Edit the SQL in `IbmiRepository.java`:

```java
private static final String INSERT_SQL =
    "INSERT INTO MYLIB.MY_TABLE " +
    "  (ID, NAME, DESCRIPTION, AMOUNT, " +
    "   RECORD_DATE, RECORD_TIME, RECORD_TIMESTAMP, RECORD_LONG, " +
    "   STATUS, CATEGORY) " +
    "VALUES " +
    "  (:id, :name, :description, :amount, " +
    "   :recordDate, :recordTime, :recordTimestamp, :recordLong, " +
    "   :status, :category)";
```

#### Matching DB2 column types
| Java type | `java.sql` type used | DB2 for IBM i type |
|---|---|---|
| `LocalDate` | `java.sql.Date` | `DATE` |
| `LocalTime` | `java.sql.Time` | `TIME` |
| `LocalDateTime` | `java.sql.Timestamp` | `TIMESTAMP` |
| `Long` | native | `BIGINT` |

---

## 4. Build & Run

```bash
# Build
mvn clean package -DskipTests

# Run
java -jar target/excel-ibmi-1.0.0.jar

# Override properties at runtime
java -jar target/excel-ibmi-1.0.0.jar \
  --spring.datasource.url=jdbc:as400://prod-ibmi/PRODLIB \
  --spring.datasource.username=PRODUSER \
  --spring.datasource.password=SECRET
```

---

## 5. API Endpoints

### Health check
```
GET /api/excel/health
```

### Row-by-row insert (tolerates partial failures)
```
POST /api/excel/upload/row-by-row
Content-Type: multipart/form-data
Body: file=<your-excel-file>
```

### Batch insert (all-or-nothing transaction)
```
POST /api/excel/upload/batch
Content-Type: multipart/form-data
Body: file=<your-excel-file>
```

**cURL example:**
```bash
curl -X POST http://localhost:8080/api/excel/upload/row-by-row \
     -F "file=@/path/to/data.xlsx"
```

### Sample response
```json
{
  "totalRows": 100,
  "successCount": 98,
  "failureCount": 2,
  "message": "98 of 100 rows inserted; 2 failed.",
  "errors": [
    { "rowNumber": 5,  "errorMessage": "ID is required." },
    { "rowNumber": 42, "errorMessage": "Duplicate ID: ABC123" }
  ]
}
```

---

## 6. Excel File Format

The default configuration expects:
- **Row 1**: Header row (skipped)
- **Row 2+**: Data rows
- Sheet index: 0 (first sheet)

Override via `application.properties`:
```properties
excel.header-row-index=0   # 0-based index of the header row
excel.sheet-index=0        # 0-based index of the sheet to read
```

---

## 7. Running Tests

```bash
mvn test
```

Tests use Mockito and do **not** require an actual IBM i connection.
