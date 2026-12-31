# Kharmine 어드민 화면 (Thymeleaf) v0.2

> **화면 구성 기준 = HTML 와이어프레임** (jay, 2026-12-21. Figma는 쓰지 않음). 원본: `wireframes/A01~A11.html`, `A13-Operators.html`(`A01-Home.html`부터 상단 메뉴로 이동. 메뉴는 2026-12-30에 좌측에서 상단 펼침 방식으로 바뀜, ADR 0038). 공통 규칙·전체 흐름: `../README.md`. 기준 스펙: `spec/admin/KHARMINE_SPEC.md` A6·A7·A10, `spec/admin/KHARMINE_WEB.md`.
> v0.2: LS 연결 목록·상세 화면을 없애고 A02 시세 현황으로 바꿈. 이에 따라 번호를 다시 매김.

## 화면
| ID | 화면 | 경로 | 권한 | 핵심 구성 |
|---|---|---|---|---|
| A01 | 운영 현황 | /admin | admin:access | 카드 4(시세 갱신·시세 지연·매핑 실패·신고), 누락 회차, 화면 갱신 요약, 매핑 실패 목록 [추정] |
| A02 | 시세 현황 | /admin/market-data · /stale · /unmapped | batch:read / configure | 제공자·모드·마지막 성공/실패·오늘 대상/성공/실패, 화면 갱신 요청 수·캐시 적중률·대기열·한도 초과, 지연 종목, 매핑 안 된 종목과 매핑 폼. 연속 실패·후보 표시 [추정] |
| A03 | 작업 목록 | /admin/jobs | batch:read | 유형(PRICE_SYNC·PRICE_REFRESH·INSTRUMENT_SYNC·DAILY_CLOSE_SYNC·PORTFOLIO_RECALCULATE·BADGE_REBUILD·REPORT_STORAGE_GC·ACCOUNT_DELETION·HOUSEKEEPING)·상태·기간·요청자 필터. PRICE_REFRESH는 기본 숨김 |
| A04 | 작업 상세 | /admin/jobs/{id} | batch:read / run | 집계, 파라미터·후속 작업, 대상별 task(종목 묶음 [추정]), 재시작·중지·취소 |
| A05 | 수동 실행 | /admin/jobs/new | batch:run | 유형별 대상(전체/종목 1~500, 포트폴리오 ID, 사용자 ID), 미리보기, dry-run 버튼 구분. 백필 없음 |
| A06 | 스케줄 | /admin/schedules · /{id} | batch:read / configure | 매일 전체 시세 갱신 23:59, 종목 마스터 07:30, 최대 시도, 화면 시세 캐시 60초(30~600), 갱신 버튼 간격 30초(10~300), 정리 작업 DAILY_REPORT_STORAGE_GC 04:00·DAILY_HOUSEKEEPING 04:30. 캐시·버튼 간격은 DB market_data_setting에 저장. 한 폼에 모음 [추정] |
| A07 | 신고 처리 | /admin/community-reports · /{id} | community:moderate | 상태 탭, 대상 콘텐츠, 숨김·처리·기각 |
| A12 | 공개 리포트 | /admin/shared-reports · /{id} | community:moderate | 공개 중·숨김 탭, 제목·닉네임 검색, 제목·요약·작성자(본문은 회원 화면 링크), 숨김·풀기(사유), 작성자 커뮤니티 제한. 배치는 A07과 같음(와이어프레임 없음, jay 2026-12-29) |
| A08 | 사용자 | /admin/users · /new · /{id} | user:read / suspend / iam:manage | 서비스 회원 계정만 다룬다(운영자 계정은 A13, ADR 0039). 마스킹 목록(계좌 수·마지막 거래 입력일), 계정 만들기(이메일·닉네임·사유 → 일회용 비밀번호 설정 링크를 한 번 보여 줌, ADR 0036), 상세에서 링크 다시 발급, 정지, 커뮤니티 제한. 링크 복사 버튼 [추정] |
| A09 | 세션 | /admin/sessions | session:*:any | 회원 세션만. 로그인됨 vs 온라인, 세션 종료 |
| A10 | 그룹·역할 | /admin/groups · /admin/roles | iam:manage | 그룹 상세(역할·멤버. 운영 그룹의 멤버는 운영자 계정이고 운영자 이메일로 더한다. GROUP_MEMBERS는 회원 전용이라 편집 없음), 역할 권한 체크박스, LAST_IAM_ADMIN_REQUIRED |
| A11 | 감사 로그 | /admin/audit-logs | audit:read | 필터, keyset. 동작 코드 이름 [추정] |
| A13 | 운영자 | /admin/operators · /new · /{id} · /admin/password | iam:manage (비밀번호 설정은 로그인 없이) | 운영자 목록(이름·이메일·상태·그룹·2단계 인증·마지막 로그인), 계정 만들기(이메일·이름·사유 → 일회용 비밀번호 설정 링크를 한 번 보여 줌), 상세에서 링크 다시 발급·정지·해제·2단계 인증 초기화, 운영자가 링크로 여는 비밀번호 설정 화면(스크립트 필요). 관리자 페이지 전용 계정이고 회원 계정과 별개(ADR 0039). 한 화면에 모은 배치·복사 버튼 [추정] |

## 흐름
- 시세: 매일 23:59 PRICE_SYNC(A04) → 평가 재계산·라벨 재생성 → 사용자 화면 반영.
- 장애: A01 실패·지연 확인 → A02 시세 현황 → 매핑 처리 또는 A04 재시작 / A05 수동 갱신(dry-run → 실제 반영).
- 신고: A07 접수 → 숨김·처리·기각 → 필요 시 A08 커뮤니티 제한.
- 계정: A08 계정 만들기 → 화면에 한 번 나온 링크를 사용자에게 직접 전달 → 사용자가 코어 S01에서 비밀번호 설정 → 로그인. 비밀번호를 잊으면 A08 상세에서 링크를 다시 발급한다(ADR 0036).
- 운영자: 최초 운영자는 서버 명령으로 만든다 → A13에서 운영자 계정 만들기 → 링크를 그 운영자에게 직접 전달 → 운영자가 `/admin/password`에서 비밀번호 설정 → A10에서 그룹에 넣으면 메뉴가 보인다. 운영자 계정으로는 서비스에, 회원 계정으로는 관리자 페이지에 로그인할 수 없다(ADR 0039).
