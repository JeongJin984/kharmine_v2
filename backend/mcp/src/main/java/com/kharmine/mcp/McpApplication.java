package com.kharmine.mcp;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * mcp 프로세스. 사용자의 AI 앱이 AI 연결 키로 붙는 {@code /mcp} 하나만 연다 (ARCH 14장, ADR 0031).
 * common에만 의존한다. 세션·시세 제공자·리포트 저장소를 쓰지 않고, AI를 부르지도 않는다.
 */
@SpringBootApplication(scanBasePackages = {"com.kharmine.common", "com.kharmine.mcp"})
public class McpApplication {

    public static void main(String[] args) {
        SpringApplication.run(McpApplication.class, args);
    }
}
