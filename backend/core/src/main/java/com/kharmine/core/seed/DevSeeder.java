package com.kharmine.core.seed;

/**
 * 로컬·테스트 전용 데모 데이터 한 묶음 (DB 11장, TEST 3장).
 *
 * <p>구현 규칙:
 * <ul>
 *   <li>몇 번을 실행해도 결과가 같아야 한다(컨테이너를 띄울 때마다 실행된다).</li>
 *   <li>원장·보유처럼 불변조건이 있는 데이터는 SQL로 직접 넣지 않고 common의 유스케이스로 넣는다.</li>
 *   <li>비밀번호·키를 코드에 적지 않는다. 필요한 값은 환경변수로 받는다.</li>
 * </ul>
 * 실행 순서는 {@code @Order}로 정한다.
 */
public interface DevSeeder {

    /** 로그에 남길 이름. 개인정보·금액을 넣지 않는다. */
    String name();

    void seed();
}
