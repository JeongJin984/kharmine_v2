package com.kharmine.common.domain.iam;

/** 권한 코드 (admin SPEC A1). 목록은 고정이며 DB에는 마이그레이션으로만 등록한다. 타인 금융정보 열람 권한은 없다. */
public final class Permissions {

    public static final String ADMIN_ACCESS = "admin:access";
    public static final String USER_READ = "user:read";
    public static final String USER_SUSPEND = "user:suspend";
    public static final String SESSION_READ_ANY = "session:read:any";
    public static final String SESSION_REVOKE_ANY = "session:revoke:any";
    public static final String COMMUNITY_MODERATE = "community:moderate";
    public static final String BATCH_READ = "batch:read";
    public static final String BATCH_RUN = "batch:run";
    public static final String BATCH_CONFIGURE = "batch:configure";
    public static final String IAM_MANAGE = "iam:manage";
    public static final String AUDIT_READ = "audit:read";

    public static final String GROUP_MEMBERS = "GROUP_MEMBERS";
    public static final String GROUP_OPERATORS = "GROUP_OPERATORS";

    private Permissions() {
    }
}
