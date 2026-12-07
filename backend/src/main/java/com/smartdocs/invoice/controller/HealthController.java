package com.smartdocs.invoice.controller;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
@RequestMapping("/api")
@CrossOrigin(origins = "${app.cors.allowed-origins}")
public class HealthController {

    private final DataSource dataSource;

    public HealthController(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    @GetMapping("/health")
    public ResponseEntity health() {
        Map body = new LinkedHashMap();
        body.put("service", "invoice-verification-backend");
        body.put("timestamp", Instant.now().toString());

        try (Connection conn = dataSource.getConnection();
             PreparedStatement stmt = conn.prepareStatement("SELECT DATABASE() AS db_name, 1 AS ok");
             ResultSet rs = stmt.executeQuery()) {

            if (rs.next()) {
                body.put("status", "UP");
                body.put("database", rs.getString("db_name"));
                body.put("databaseConnected", true);
                return ResponseEntity.ok(body);
            }
        } catch (Exception ex) {
            body.put("status", "DEGRADED");
            body.put("databaseConnected", false);
            body.put("error", ex.getMessage());
            return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
        }

        body.put("status", "DOWN");
        body.put("databaseConnected", false);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(body);
    }
}
