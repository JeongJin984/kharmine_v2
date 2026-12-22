package com.kharmine.admin;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.kharmine.common.testsupport.KharmineMySql;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/** M0: admin 앱이 실제 MySQL로 뜨고, 로그인 수단이 생기기 전에는 /admin/** 전부를 거부한다. */
@SpringBootTest
@AutoConfigureMockMvc
class AdminBoundaryIT {

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry registry) {
        KharmineMySql.register(registry);
    }

    @Autowired
    MockMvc mvc;

    @Test
    void adminPagesAreDeniedWithoutAuthentication() throws Exception {
        mvc.perform(get("/admin"))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("Cache-Control", containsString("no-store")));
        mvc.perform(get("/admin/users")).andExpect(status().isUnauthorized());
    }

    @Test
    void formPostWithoutCsrfTokenIsRejected() throws Exception {
        mvc.perform(post("/admin/users")).andExpect(status().isForbidden());
    }

    @Test
    void healthIsPublicAndShowsNoDetails() throws Exception {
        mvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components").doesNotExist());
    }
}
