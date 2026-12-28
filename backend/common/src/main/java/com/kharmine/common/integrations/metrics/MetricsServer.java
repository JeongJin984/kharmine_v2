package com.kharmine.common.integrations.metrics;

import com.sun.net.httpserver.HttpServer;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * 지표만 내는 별도 관리 포트 (ADR 0015). {@code METRICS_PORT}를 주었을 때만 {@code GET /actuator/prometheus}를 연다.
 * 서비스 포트에는 지표 경로가 없고, 이 포트는 외부에 공개하지 않는다(compose에서 호스트에 열지 않음).
 * 웹 서버가 없는 worker도 같은 방식으로 내도록 JDK 내장 서버를 쓴다.
 */
@Component
@ConditionalOnExpression("!'${kharmine.metrics.port:}'.isBlank()")
public class MetricsServer implements SmartLifecycle {

    public static final String PATH = "/actuator/prometheus";
    private static final String CONTENT_TYPE = "text/plain; version=0.0.4; charset=utf-8";
    private static final Logger log = LoggerFactory.getLogger(MetricsServer.class);

    private final PrometheusMeterRegistry registry;
    private final int port;
    private HttpServer server;
    private ExecutorService executor;

    MetricsServer(PrometheusMeterRegistry registry, @Value("${kharmine.metrics.port}") int port) {
        this.registry = registry;
        this.port = port;
    }

    @Override
    public synchronized void start() {
        try {
            server = HttpServer.create(new InetSocketAddress(port), 0);
        } catch (IOException e) {
            throw new IllegalStateException("Metrics port could not be opened.", e);
        }
        executor = Executors.newSingleThreadExecutor(task -> {
            Thread thread = new Thread(task, "kharmine-metrics");
            thread.setDaemon(true);
            return thread;
        });
        server.setExecutor(executor);
        server.createContext("/", exchange -> {
            try (exchange) {
                if (!PATH.equals(exchange.getRequestURI().getPath())) {
                    exchange.sendResponseHeaders(404, -1);
                } else if (!"GET".equals(exchange.getRequestMethod())) {
                    exchange.sendResponseHeaders(405, -1);
                } else {
                    byte[] body = registry.scrape(CONTENT_TYPE).getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", CONTENT_TYPE);
                    exchange.sendResponseHeaders(200, body.length);
                    exchange.getResponseBody().write(body);
                }
            }
        });
        server.start();
        log.info("Metrics are served on the management port. port={}", port());
    }

    /** 실제로 열린 포트(설정이 0이면 임의 포트). */
    public synchronized int port() {
        return server == null ? -1 : server.getAddress().getPort();
    }

    @Override
    public synchronized void stop() {
        if (server != null) {
            server.stop(0);
            executor.shutdownNow();
            server = null;
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return server != null;
    }
}
