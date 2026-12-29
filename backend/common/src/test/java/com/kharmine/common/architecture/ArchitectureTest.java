package com.kharmine.common.architecture;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;
import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noFields;

import com.tngtech.archunit.core.importer.ImportOption;
import com.tngtech.archunit.junit.AnalyzeClasses;
import com.tngtech.archunit.junit.ArchTest;
import com.tngtech.archunit.lang.ArchRule;

/** common 안의 계층 의존 방향 (ARCH 6장): domain ← application ← persistence·integrations. */
@AnalyzeClasses(packages = "com.kharmine.common", importOptions = ImportOption.DoNotIncludeTests.class)
class ArchitectureTest {

    private static final String DOMAIN = "com.kharmine.common.domain..";
    private static final String APPLICATION = "com.kharmine.common.application..";
    private static final String PERSISTENCE = "com.kharmine.common.persistence..";
    private static final String INTEGRATIONS = "com.kharmine.common.integrations..";
    /** 웹 앱(core·admin)만 쓰는 서블릿·보안 어댑터. */
    private static final String SECURITY = "com.kharmine.common.security..";

    @ArchTest
    static final ArchRule domainKnowsNoFrameworkOrOuterLayer = noClasses()
            .that().resideInAPackage(DOMAIN)
            .should().dependOnClassesThat().resideInAnyPackage(
                    "org.springframework..",
                    "jakarta.persistence..",
                    "org.hibernate..",
                    "jakarta.servlet..",
                    "tools.jackson..",
                    "com.fasterxml.jackson..",
                    "software.amazon.awssdk..",
                    APPLICATION,
                    PERSISTENCE,
                    INTEGRATIONS,
                    SECURITY);

    @ArchTest
    static final ArchRule applicationDoesNotDependOnAdapters = noClasses()
            .that().resideInAPackage(APPLICATION)
            .should().dependOnClassesThat().resideInAnyPackage(PERSISTENCE, INTEGRATIONS, SECURITY, "jakarta.servlet..");

    @ArchTest
    static final ArchRule persistenceAndIntegrationsAreIndependent = noClasses()
            .that().resideInAPackage(PERSISTENCE)
            .should().dependOnClassesThat().resideInAPackage(INTEGRATIONS)
            .allowEmptyShould(true);

    @ArchTest
    static final ArchRule servletAndWebSecurityOnlyInSecurityPackage = noClasses()
            .that().resideOutsideOfPackage(SECURITY)
            .should().dependOnClassesThat().resideInAnyPackage(
                    "jakarta.servlet..", "org.springframework.security.web..", "org.springframework.web..");

    @ArchTest
    static final ArchRule adaptersDoNotDependOnEachOther = noClasses()
            .that().resideInAnyPackage(PERSISTENCE, INTEGRATIONS)
            .should().dependOnClassesThat().resideInAPackage(SECURITY);

    @ArchTest
    static final ArchRule externalSdksOnlyInIntegrations = noClasses()
            .that().resideOutsideOfPackage(INTEGRATIONS)
            .should().dependOnClassesThat().resideInAnyPackage("software.amazon.awssdk..", "java.net.http..");

    @ArchTest
    static final ArchRule commonDoesNotKnowTheApps = noClasses()
            .should().dependOnClassesThat().resideInAnyPackage(
                    "com.kharmine.core..", "com.kharmine.admin..", "com.kharmine.worker..", "com.kharmine.mcp..");

    @ArchTest
    static final ArchRule domainHasNoFloatingPointFields = noFields()
            .that().areDeclaredInClassesThat().resideInAPackage(DOMAIN)
            .should().haveRawType(float.class)
            .orShould().haveRawType(double.class)
            .orShould().haveRawType(Float.class)
            .orShould().haveRawType(Double.class);
}
