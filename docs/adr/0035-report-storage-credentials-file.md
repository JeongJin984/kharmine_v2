# ADR 0035: AWS 밖의 서버에서는 S3 자격 증명을 파일로 준다

- **ID:** ADR-0035 (2026-12-29, jay 결정: 운영을 AWS 밖의 자체 서버에 올리고, 리포트 본문은 실제 S3에 둔다. 키는 서버의 파일로 둔다.)
- **배경:** ARCH 5.1은 운영에서 IAM 역할만 쓰고 정적 키를 금지했다. IAM 역할은 AWS 안의 컴퓨터만 받을 수 있어, 자체 서버에서는 S3에 붙을 방법이 없었다. 시작 검사는 운영에서 환경변수 `AWS_SECRET_ACCESS_KEY`가 있으면 시작을 막는다.

## 선택

1. **AWS 안에서는 그대로 IAM 역할.** 바꾸지 않는다.
2. **AWS 밖에서는 전용 IAM 사용자의 키를 파일로만 준다.** 배포 대상 호스트의 AWS 자격 증명 파일을 `deploy.report-storage.yaml`이 api·worker 컨테이너의 `/run/secrets`로 연결하고, SDK가 `AWS_SHARED_CREDENTIALS_FILE`로 읽는다. admin·mcp는 받지 않는다.
3. **환경변수 금지는 그대로.** 시작 검사(`PLAINTEXT_KEY_CONFIGURED`)와 AT-57을 바꾸지 않았다. 키 값은 env 파일·환경변수·이미지·DB·로그에 두지 않는다.
4. **권한은 리포트 본문만.** 그 사용자는 버킷의 `reports/v1/*`에 `PutObject`·`GetObject`·`DeleteObject`·`DeleteObjectVersion`, 버킷에 prefix를 제한한 `ListBucketVersions`만 가진다. 콘솔 로그인은 주지 않는다.
5. **앱 코드는 바꾸지 않았다.** S3 클라이언트는 원래 SDK 기본 공급자 체인을 쓴다.

## 대안

- **IAM Roles Anywhere:** 정적 키가 없다. 사설 CA와 자격 증명 도우미를 운영해야 해서 혼자 운영하는 서버에는 과하다. 필요해지면 이쪽으로 옮긴다.
- **서버의 S3 호환 저장소(SeaweedFS)를 운영에 쓴다:** 시작 검사와 DB 6.1의 버킷 규칙을 바꿔야 하고 본문 백업을 직접 해야 한다.
- **환경변수로 준다:** 프로세스 목록·진단 출력에 드러나기 쉽다. 시작 검사를 풀어야 한다.

## 영향

- 오래 가는 키가 서버 디스크에 있다. 서버가 뚫리면 리포트 본문을 읽고 지울 수 있다(버킷 버전 관리로 지운 것은 되살릴 수 있다). 다른 AWS 자원에는 닿지 않는다.
- api와 worker가 같은 키를 쓴다. ARCH 5.1의 역할별 최소 권한(api는 쓰기·읽기, worker만 삭제)은 AWS 밖에서는 나뉘지 않는다.
- 키 교체는 수동이다: 새 키 발급 → 파일 교체 → api·worker 다시 만들기 → 옛 키 삭제.
- 확인한 것: 로컬 S3 호환 서버에 환경변수 키 없이 자격 증명 파일만으로 붙었고, 틀린 파일로는 붙지 못했다. 실제 S3와 위 IAM 정책은 확인하지 않았다.

## 되돌리기

`docker/compose/deploy.report-storage.yaml`과 배포 스크립트의 `REPORT_STORAGE_CREDENTIALS_FILE` 부분을 지우고 ARCH 5.1의 문장을 되돌린다. IAM 사용자와 키를 지운다.

**관련 요구사항:** ARCH 5.1·6장·8장, DB 6.1, AT-57, ADR 0034.
