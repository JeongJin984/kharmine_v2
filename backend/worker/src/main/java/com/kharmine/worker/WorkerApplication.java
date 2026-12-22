package com.kharmine.worker;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * worker 프로세스. 큐에서 작업을 claim해 처리한다(M2부터). 공개 관리 API를 두지 않는다 (ARCH 3장).
 * 작업은 기동 시 자동 실행하지 않고 {@code JobOperator}로만 시작한다 (ARCH 12.1).
 */
@SpringBootApplication(scanBasePackages = {"com.kharmine.common", "com.kharmine.worker"})
public class WorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(WorkerApplication.class, args);
    }
}
