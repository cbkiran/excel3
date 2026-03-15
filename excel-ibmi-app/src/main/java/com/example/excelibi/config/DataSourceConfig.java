package com.example.excelibi.config;

import com.zaxxer.hikari.HikariDataSource;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;

import javax.sql.DataSource;

/**
 * Explicit DataSource configuration for IBM i (AS/400) DB2.
 *
 * Spring Boot auto-configuration will normally pick up datasource properties
 * from application.properties, but this class allows you to add IBM i-specific
 * connection properties programmatically if needed.
 */
@Configuration
public class DataSourceConfig {

    @Bean
    @Primary
    @ConfigurationProperties("spring.datasource.hikari")
    public DataSource ibmiDataSource(DataSourceProperties properties) {
        HikariDataSource ds = properties
                .initializeDataSourceBuilder()
                .type(HikariDataSource.class)
                .build();

        // IBM i-specific connection properties
        // These can also be set in the JDBC URL but are listed here for clarity
        ds.addDataSourceProperty("naming",        "system");   // system or sql
        ds.addDataSourceProperty("errors",        "full");
        ds.addDataSourceProperty("date format",   "iso");
        ds.addDataSourceProperty("time format",   "iso");
        ds.addDataSourceProperty("transaction isolation", "none"); // Adjust for your needs
        ds.addDataSourceProperty("prompt",        "false");    // Suppress AS400 sign-on prompt
        ds.addDataSourceProperty("secure",        "false");    // Set true for TLS

        return ds;
    }
}
