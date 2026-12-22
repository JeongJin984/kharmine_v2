package com.kharmine.core.support;

import com.kharmine.common.application.report.ReportBodyStore;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 메모리 리포트 저장소. 장애 주입과 호출 횟수 확인에 쓴다.
 * 실제 S3 프로토콜(조건부 쓰기·체크섬·버전 삭제)은 common의 S3ReportBodyStoreIT가 S3 호환 컨테이너로 확인한다.
 */
public final class FakeReportBodyStore implements ReportBodyStore {

    private final Map<String, byte[]> objects = new ConcurrentHashMap<>();
    private final AtomicInteger failPuts = new AtomicInteger();
    private volatile boolean unavailable;
    public final AtomicInteger puts = new AtomicInteger();
    public final AtomicInteger gets = new AtomicInteger();
    public final AtomicInteger deletes = new AtomicInteger();

    @Override
    public void put(String objectKey, byte[] body, String sha256Hex) {
        puts.incrementAndGet();
        if (unavailable || failPuts.getAndUpdate(n -> Math.max(0, n - 1)) > 0) {
            throw new StorageUnavailableException("put", null);
        }
        if (objects.putIfAbsent(objectKey, body.clone()) != null) {
            throw new ObjectAlreadyExistsException();
        }
    }

    @Override
    public byte[] get(String objectKey) {
        gets.incrementAndGet();
        if (unavailable) {
            throw new StorageUnavailableException("get", null);
        }
        byte[] body = objects.get(objectKey);
        if (body == null) {
            throw new ObjectMissingException();
        }
        return body.clone();
    }

    @Override
    public void delete(String objectKey) {
        deletes.incrementAndGet();
        if (unavailable) {
            throw new StorageUnavailableException("delete", null);
        }
        objects.remove(objectKey);
    }

    /** 다음 n번의 업로드를 실패시킨다. */
    public void failNextPuts(int count) {
        failPuts.set(count);
    }

    public void setUnavailable(boolean value) {
        unavailable = value;
    }

    /** 저장된 파일을 몰래 바꾼다(무결성 검사 확인용). */
    public void tamper(String objectKey, byte[] body) {
        objects.put(objectKey, body);
    }

    public boolean exists(String objectKey) {
        return objects.containsKey(objectKey);
    }

    public java.util.Set<String> keys() {
        return java.util.Set.copyOf(objects.keySet());
    }

    public void resetFaults() {
        unavailable = false;
        failPuts.set(0);
    }
}
