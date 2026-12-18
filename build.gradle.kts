import org.jetbrains.kotlin.gradle.tasks.KotlinCompile
import uk.gov.justice.digital.hmpps.gradle.PortForwardRDSTask
import uk.gov.justice.digital.hmpps.gradle.PortForwardRedisTask
import uk.gov.justice.digital.hmpps.gradle.RevealSecretsTask

plugins {
  id("uk.gov.justice.hmpps.gradle-spring-boot") version "11.1.2"
  kotlin("plugin.spring") version "2.4.20"
  kotlin("plugin.jpa") version "2.4.20"
  id("org.jetbrains.kotlinx.kover") version "0.9.9"
  idea
}

configurations {
  testImplementation { exclude(group = "org.junit.vintage") }
}

// CVE-2026-101356 / CVE-2026-101296 (fixed in 11.0.27) - spring boot 4.2.0 brings 11.0.27; pin to latest 11.0.29. Remove once the hmpps gradle plugin brings 11.0.29 or later
extra["tomcat.version"] = "11.0.29"

dependencies {
  implementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-starter:3.2.0-beta")
  implementation("uk.gov.justice.service.hmpps:hmpps-sqs-spring-boot-starter:7.6.0")
  implementation("org.springframework.boot:spring-boot-starter-webflux")
  implementation("org.springframework.boot:spring-boot-starter-data-jpa")
  implementation("org.springframework.boot:spring-boot-starter-flyway")
  implementation("org.springframework.boot:spring-boot-starter-security")
  implementation("org.springframework.boot:spring-boot-starter-webclient")
  implementation("org.springframework.security:spring-security-access")
  implementation("org.springframework.boot:spring-boot-starter-validation")
  implementation("com.github.ben-manes.caffeine:caffeine")
  implementation("io.opentelemetry.instrumentation:opentelemetry-instrumentation-annotations:2.31.1")
  implementation("io.opentelemetry:opentelemetry-extension-kotlin:1.66.0")

  runtimeOnly("org.flywaydb:flyway-database-postgresql")
  implementation("com.zaxxer:HikariCP:7.1.0")
  runtimeOnly("org.postgresql:postgresql:42.7.15")
  implementation("com.fasterxml.uuid:java-uuid-generator:5.2.0")
  // springdoc 3.2.1+ moves to swagger-core 3 (jackson 3), which swagger-parser (used in OpenApiDocsTest) doesn't support yet
  implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.0")
  // DOMPurify CVE-2026-109344/109345/116802/116803/116804 - fixed in dompurify 3.4.17; remove once springdoc brings swagger-ui 5.35.1 or later.
  // Keep in step with springdoc.swagger-ui.version in application.yml
  implementation("org.webjars:swagger-ui:5.36.0")

  testImplementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-starter-test:3.2.0-beta")
  testImplementation("org.springframework.boot:spring-boot-starter-webclient-test")
  testImplementation("org.springframework.boot:spring-boot-starter-webflux-test")
  testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
  testImplementation("org.wiremock:wiremock-standalone:3.13.2")

  testImplementation("com.pauldijou:jwt-core_2.11:5.0.0")
  testImplementation("org.awaitility:awaitility-kotlin:4.3.0")
  testImplementation("org.mockito:mockito-inline:5.2.0")
  testImplementation("io.swagger.parser.v3:swagger-parser:2.1.48") {
    exclude(group = "io.swagger.core.v3")
  }
  testImplementation("org.springframework.security:spring-security-test")
  testImplementation("io.opentelemetry:opentelemetry-sdk-testing")
  testImplementation("org.testcontainers:testcontainers-localstack:2.0.5")
  testImplementation("org.testcontainers:testcontainers-postgresql:2.0.5")
}

kotlin {
  jvmToolchain(25)
}

java {
  sourceCompatibility = JavaVersion.VERSION_25
  targetCompatibility = JavaVersion.VERSION_25
}

tasks {
  register<PortForwardRDSTask>("portForwardRDS") {
    namespacePrefix = "hmpps-locations-inside-prison"
  }

  register<PortForwardRedisTask>("portForwardRedis") {
    namespacePrefix = "hmpps-locations-inside-prison"
  }

  register<RevealSecretsTask>("revealSecrets") {
    namespacePrefix = "hmpps-locations-inside-prison"
  }

  withType<KotlinCompile> {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25
  }

  // Schema documentation helpers - see .github/workflows/schema-spy.yml. These build the database and
  // export the reference data for the data dictionary, and are not part of the normal suite.
  test {
    maxHeapSize = "2g"
    if (project.hasProperty("init-db")) {
      include("**/InitialiseDatabase.class", "**/ExportReferenceData.class")
      systemProperty("referenceDataOutput", project.findProperty("referenceDataOutput") ?: "reference-data.csv")
    } else {
      exclude("**/InitialiseDatabase.class", "**/ExportReferenceData.class")
    }
  }
}
