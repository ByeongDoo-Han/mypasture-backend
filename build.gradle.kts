import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("jvm") version "2.4.21"
    kotlin("plugin.spring") version "2.4.21"
    id("org.springframework.boot") version "4.2.0"
    id("io.spring.dependency-management") version "1.1.7"
    kotlin("plugin.noarg") version "2.4.21"
    kotlin("kapt") version "2.4.21"
}

group = "com.example"
version = "0.0.1-SNAPSHOT"
description = "mypasture"

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(17))
    }
}

kotlin {
    jvmToolchain(17)

    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// Kotlin 2.4의 plugin.jpa는 엔티티에 all-open을 적용해 LAZY 연관관계 로딩 동작이 바뀝니다.
// 연관관계 정상화(#260) 전까지 JPA 기본 생성자만 생성하고 엔티티는 final로 유지합니다.
noArg {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.Embeddable")
    annotation("jakarta.persistence.MappedSuperclass")
}

repositories {
    mavenCentral()
}

extra["springAiVersion"] = "2.0.0"

dependencies {
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.security:spring-security-oauth2-jose")
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-webflux")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
    implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-data-redis")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:2.8.14")
    implementation("com.google.firebase:firebase-admin:9.4.3")
    implementation("com.apple.itunes.storekit:app-store-server-library:5.2.0")
    implementation("org.flywaydb:flyway-core")
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("org.jetbrains.kotlin:kotlin-reflect")

    runtimeOnly("org.postgresql:postgresql")
    developmentOnly("com.h2database:h2")
    testRuntimeOnly("com.h2database:h2")

    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.security:spring-security-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

dependencies {
    annotationProcessor("org.springframework.boot:spring-boot-configuration-processor")
    kapt("org.springframework.boot:spring-boot-configuration-processor")
}

dependencyManagement {
    imports {
        mavenBom("org.springframework.ai:spring-ai-bom:${property("springAiVersion")}")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
    // 여러 Spring 통합 테스트 컨텍스트가 기본 512MB에서 반복 GC를 일으키지 않도록 제한을 명시합니다.
    maxHeapSize = "1g"
}

tasks.named<Test>("test") {
    // 활동 통합 검사를 포함한 Spring context들이 기본 512MiB에서 OOM이 발생하지 않게 확보합니다.
    maxHeapSize = "1g"
    // 많은 통합 테스트를 연속 실행할 때 컨텍스트와 백그라운드 스레드가 누적되지 않게 JVM을 교체합니다.
    forkEvery = 20
    systemProperty("spring.test.context.cache.maxSize", "8")
    // 개발자별 .env.local이 Firebase, OpenAI 등 통합 테스트 설정을 오염시키지 않게 격리합니다.
    systemProperty("spring.profiles.active", "test")
    systemProperty("app.auth.email-verification.required", "false")
    // 정책 외 기존 테스트 fixture는 동의 UI 계약을 다루지 않으므로 정책 통합 테스트에서만 다시 활성화합니다.
    systemProperty("app.policy.enforcement-enabled", "false")
    useJUnitPlatform {
        excludeTags("openai-live", "billing-postgres")
    }
}

/** 실제 과금 API는 명시적으로 실행할 때만 호출해 일반 테스트와 CI의 비용 발생을 막습니다. */
tasks.register<Test>("openAiSmokeTest") {
    group = "verification"
    description = "Runs the opt-in, minimal-token OpenAI API smoke test."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    useJUnitPlatform {
        includeTags("openai-live")
    }
    testLogging {
        events("passed", "failed")
        showStandardStreams = true
    }
}

/** 운영 DB를 지정할 수 없는 고정 loopback 테스트 DB에서 결제의 행 잠금 동작을 확인합니다. */
tasks.register<Test>("billingPostgresTest") {
    group = "verification"
    description = "Runs billing concurrency tests against the disposable local PostgreSQL database."
    testClassesDirs = sourceSets["test"].output.classesDirs
    classpath = sourceSets["test"].runtimeClasspath
    systemProperty("spring.profiles.active", "test")
    systemProperty("spring.datasource.url", "jdbc:postgresql://127.0.0.1:55439/mypasture_billing_test")
    systemProperty("spring.datasource.driver-class-name", "org.postgresql.Driver")
    systemProperty("spring.datasource.username", "billing_test")
    systemProperty("spring.datasource.password", "billing_test_only")
    filter {
        includeTestsMatching("*BillingLedgerTests")
        includeTestsMatching("*BillingVerificationTests")
        includeTestsMatching("*BillingMigrationPostgresTests")
    }
    outputs.upToDateWhen { false }
}
