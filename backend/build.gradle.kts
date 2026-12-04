// implements: [T1, testing.coverage]
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.springframework.boot.gradle.plugin.SpringBootPlugin

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.kotlin.jpa)
    alias(libs.plugins.spring.boot)
    jacoco
}

group = "nl.voorraad"
version = "0.1.0"

java { toolchain { languageVersion = JavaLanguageVersion.of(25) } }

kotlin {
    compilerOptions {
        jvmTarget = JvmTarget.JVM_25
        allWarningsAsErrors = true
        freeCompilerArgs.addAll("-Xjsr305=strict") // param-property is default sinds Kotlin 2.4
    }
}

// kotlin-jpa maakt no-arg constructors; all-open zodat Hibernate proxies kan maken (trap-test KotlinOpenTest)
allOpen {
    annotation("jakarta.persistence.Entity")
    annotation("jakarta.persistence.MappedSuperclass")
    annotation("jakarta.persistence.Embeddable")
}

dependencies {
    implementation(platform(SpringBootPlugin.BOM_COORDINATES))
    implementation("org.springframework.boot:spring-boot-starter-webmvc")
    implementation("org.springframework.boot:spring-boot-starter-data-jpa")
    implementation("org.springframework.boot:spring-boot-starter-flyway")
    implementation("org.springframework.boot:spring-boot-starter-validation")
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    implementation("org.springframework.boot:spring-boot-starter-security")
    implementation("org.springframework.boot:spring-boot-starter-mail")
    implementation(libs.bouncycastle)
    implementation(libs.pdfbox)
    implementation(libs.awssdk.s3)
    implementation(libs.anthropic)
    implementation("org.flywaydb:flyway-database-postgresql")
    implementation("tools.jackson.module:jackson-module-kotlin")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    runtimeOnly("org.postgresql:postgresql")

    testImplementation(platform(SpringBootPlugin.BOM_COORDINATES))
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
    testImplementation("org.springframework.boot:spring-boot-testcontainers")
    testImplementation("org.springframework.boot:spring-boot-starter-security-test")
    testImplementation("org.testcontainers:testcontainers-postgresql")
    testImplementation("org.testcontainers:testcontainers-junit-jupiter")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testImplementation(libs.archunit)
    testImplementation(libs.springdoc) // T20 AC53: OpenAPI alleen in tests, niet in de productie-image
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.test {
    useJUnitPlatform()
    // lokaal: Docker Hub 429 -> mirror (DV5); CI zet deze variabelen niet
    environment("TESTCONTAINERS_RYUK_DISABLED", System.getenv("TESTCONTAINERS_RYUK_DISABLED") ?: "false")
    reports.junitXml.required = true
    systemProperty("voorraad.openapi.update", System.getProperty("voorraad.openapi.update") ?: "false")
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport { reports { xml.required = true } }

// implements: [deployment.containers, T25] — één jar met de gebouwde SPA (frontend/dist, gebouwd door npm run build) als statics
tasks.bootJar {
    archiveFileName = "app.jar"
    from(layout.projectDirectory.dir("../frontend/dist")) { into("BOOT-INF/classes/static") }
}
