# ADR 0002: 로컬 S3 호환 서버는 SeaweedFS

- **ID:** ADR-0002 (2026-12-22)
- **배경:** ARCH 5.1은 MinIO를 기본으로 삼지 말고, 조건부 쓰기(`If-None-Match`)와 버전 관리를 지원하는 S3 호환 서버를 골라 버전을 고정하라고 한다.
- **대안:** (a) SeaweedFS 4.59 (b) Garage v2.6.0 (c) MinIO.
  - Garage: 공식 호환성 문서에 객체 버전 관리 미지원(PutBucketVersioning·ListObjectVersions 없음), PutObject의 `If-None-Match` 처리도 확인되지 않음.
  - MinIO: 저장소가 보관 처리되어 커뮤니티판은 소스만 제공.
- **선택:** (a) `chrislusf/seaweedfs:4.59`(기본 명령 `weed mini`, S3 포트 8333, 환경변수 `AWS_ACCESS_KEY_ID`·`AWS_SECRET_ACCESS_KEY`로 정적 키).
- **확인한 것(2026-12-22, curl SigV4로 직접 호출):** 버킷 생성, 버전 관리 켜기·조회, `If-None-Match: *` 신규 PUT 200 / 같은 키 재PUT 412 `PreconditionFailed`, `x-amz-checksum-sha256` 불일치 400, 버전 목록, `versionId` 지정 삭제 204, 익명 접근 403.
- **확인하지 못한 것:** AWS SDK for Java 2.x `S3Client`로의 호출(트레일러 체크섬 포함). 리포트 저장 코드를 만드는 M3에서 Testcontainers로 확인한다. 실제 AWS의 버킷 정책·암호화·퍼블릭 차단은 운영 전 승인 환경에서 확인한다(TEST 6장).
- **영향:** `compose.yaml`의 `objectstore` 서비스. M0에는 이 저장소를 쓰는 애플리케이션 코드가 없다.
- **되돌리기:** `ReportBodyStore` 뒤에 있으므로 이미지와 엔드포인트 설정만 바꾼다.
- **관련 요구사항:** ARCH 5.1, DB 6.1, AT-77·78(M3).
