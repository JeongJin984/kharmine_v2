package com.kharmine.core.contract;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** `spec/core/KHARMINE_REST_API.md`의 엔드포인트 표. 성공 상태·조건·설명의 기준이다. */
final class RestApiSpec {

    /** @param conditions 표의 "권한·조건" 칸(I·M·R 포함) */
    record Endpoint(String method, String path, String conditions, List<Integer> successStatuses, String description) {
    }

    private static final Pattern ROW = Pattern.compile(
            "^\\| (GET|POST|PUT|PATCH|DELETE) \\| `([^`]+)` \\|([^|]*)\\| (\\d{3}(?: / \\d{3})*) \\| (.*) \\|$");

    private RestApiSpec() {
    }

    static Path repositoryRoot() {
        Path dir = Path.of("").toAbsolutePath();
        while (dir != null && !Files.isDirectory(dir.resolve("spec/core"))) {
            dir = dir.getParent();
        }
        if (dir == null) {
            throw new IllegalStateException("spec/core를 찾을 수 없다");
        }
        return dir;
    }

    /** 키는 {@code "GET /accounts"}. */
    static Map<String, Endpoint> read() {
        Map<String, Endpoint> endpoints = new TreeMap<>();
        try {
            for (String line : Files.readAllLines(repositoryRoot().resolve("spec/core/KHARMINE_REST_API.md"))) {
                Matcher row = ROW.matcher(line.strip());
                if (row.matches()) {
                    String path = row.group(2).replaceAll("\\?.*", "");
                    Endpoint endpoint = new Endpoint(
                            row.group(1), path, row.group(3).strip(), java.util.Arrays.stream(row.group(4).split(" / ")).map(Integer::valueOf).toList(),
                            row.group(5).replace("\\|", "|").replace("**", "").strip());
                    if (endpoints.put(row.group(1) + " " + path, endpoint) != null) {
                        throw new IllegalStateException("REST_API 표에 두 번 나온다: " + path);
                    }
                }
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return endpoints;
    }
}
