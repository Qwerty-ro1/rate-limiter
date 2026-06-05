package com.portfolio.ratelimiter;

import org.junit.jupiter.api.Test;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.ForkJoinPool;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

class ConcurrencyTest {

    @Test
    void simulateConcurrentSpike() {
        HttpClient client = HttpClient.newHttpClient();

        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create("http://localhost:8080/api/v1/heavy/report"))
                .POST(HttpRequest.BodyPublishers.noBody())
                .build();

        System.out.println("Blasting 10 concurrent requests...");

        // Using a parallel stream to utilize JVM's worker thread pools simultaneously
        List<Integer> statuses = IntStream.range(0, 10)
                .parallel()
                .mapToObj(i -> {
                    try {
                        return client.send(request, HttpResponse.BodyHandlers.discarding()).statusCode();
                    } catch (Exception e) {
                        return 500;
                    }
                })
                .collect(Collectors.toList());

        // Count how many got through vs how many got rate-limited
        long count200 = statuses.stream().filter(s -> s == 200).count();
        long count429 = statuses.stream().filter(s -> s == 429).count();

        System.out.println("Successful Requests (200 OK): " + count200);
        System.out.println("Blocked Requests (429 Too Many Requests): " + count429);
    }
}