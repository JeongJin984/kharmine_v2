package com.kharmine.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * admin 프로세스. Thymeleaf 서버 렌더링으로 {@code /admin/**}만 서빙한다 (admin ARCH 2장).
 * common에만 의존하고, 시세 제공자·S3를 부르지 않는다. 화면은 M1·M5에서 추가한다.
 */
@SpringBootApplication(scanBasePackages = {"com.kharmine.common", "com.kharmine.admin"})
public class AdminApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdminApplication.class, args);
    }
}
