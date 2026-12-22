package com.kharmine.common.application.report;

/**
 * 발행된 리포트 본문의 객체 저장소 (ARCH 5.1, DB 6.1). 구현(S3)은 integrations 패키지에 둔다.
 * 같은 키를 덮어쓰지 않는다. 키에는 사용자 정보가 없다.
 */
public interface ReportBodyStore {

    /** 저장소에 일시적으로 닿지 못함. 호출자는 503으로 돌려주고 같은 멱등키로 다시 시도할 수 있다. */
    class StorageUnavailableException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public StorageUnavailableException(String operation, Throwable cause) {
            super("Report storage is unavailable: " + operation, cause);
        }
    }

    /** 이미 있는 키면 실패한다(조건부 쓰기). */
    class ObjectAlreadyExistsException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ObjectAlreadyExistsException() {
            super("Report object already exists");
        }
    }

    /** 있어야 할 파일이 없다. */
    class ObjectMissingException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public ObjectMissingException() {
            super("Report object is missing");
        }
    }

    void put(String objectKey, byte[] body, String sha256Hex);

    byte[] get(String objectKey);

    /** 모든 버전을 지운다. 없는 키는 조용히 넘어간다. */
    void delete(String objectKey);
}
