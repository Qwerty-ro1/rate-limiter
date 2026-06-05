package com.portfolio.ratelimiter.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class RateLimiterController {

    @GetMapping("/public/catalog")
    public ResponseEntity<String> getPublicCatalog() {
        return ResponseEntity.ok("Successfully fetched public catalog data.");
    }

    @GetMapping("/premium/analytics")
    public ResponseEntity<String> getPremiumAnalytics() {
        return ResponseEntity.ok("Successfully fetched premium analytics dashboard metrics.");
    }

    @PostMapping("/heavy/report")
    public ResponseEntity<String> generateHeavyReport() {
        return ResponseEntity.ok("Report generation completed successfully without starving the database.");
    }
}