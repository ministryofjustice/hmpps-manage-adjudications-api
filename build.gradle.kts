import uk.gov.justice.digital.hmpps.gradle.PortForwardRDSTask
import uk.gov.justice.digital.hmpps.gradle.PortForwardRedisTask
import uk.gov.justice.digital.hmpps.gradle.RevealSecretsTask

plugins {
  id("uk.gov.justice.hmpps.gradle-spring-boot") version "11.1.2"
  id("jacoco")
  kotlin("plugin.spring") version "2.4.21"
  kotlin("plugin.jpa") version "2.4.21"
  idea
}

configurations {
  testImplementation { exclude(group = "org.junit.vintage") }
  configureEach {
    // Entity mappings use annotations. Hibernate does not need the JAXB XML provider (CVE-2026-92877).
    exclude(group = "org.glassfish.jaxb", module = "jaxb-runtime")
  }
}

repositories {
  maven { url = uri("https://repo.spring.io/milestone") }
  mavenCentral()
}

extra["jackson-2-bom.version"] = "2.22.4"
extra["jackson-bom.version"] = "3.3.0"
extra["logback.version"] = "1.6.5"
extra["netty.version"] = "4.2.18.Final"
extra["httpcore5.version"] = "5.4.3"
extra["postgresql.version"] = "42.7.15"

dependencies {
  implementation("org.springframework.boot:spring-boot-starter-webflux")
  implementation("org.springframework.boot:spring-boot-starter-security")
  implementation("org.springframework.boot:spring-boot-starter-oauth2-resource-server")
  implementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-starter:3.1.0")
  implementation("org.springframework.boot:spring-boot-starter-oauth2-client")
  implementation("org.springframework.boot:spring-boot-starter-data-jpa")
  implementation("org.springframework.boot:spring-boot-starter-actuator")
  implementation("tools.jackson.module:jackson-module-kotlin")
  implementation("com.fasterxml.jackson.module:jackson-module-kotlin")
  implementation("org.apache.commons:commons-text:1.15.0")
  implementation("io.swagger:swagger-annotations:1.6.17")
  implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.2.0")

  implementation("uk.gov.justice.service.hmpps:hmpps-sqs-spring-boot-starter:7.6.0")
  implementation("io.opentelemetry:opentelemetry-api:1.68.0")
  implementation("io.opentelemetry.instrumentation:opentelemetry-instrumentation-annotations:2.34.0")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor:1.11.0")
  developmentOnly("com.h2database:h2:2.5.252")
  testRuntimeOnly("com.h2database:h2:2.5.252")
  implementation("org.springframework.boot:spring-boot-starter-flyway")
  runtimeOnly("org.flywaydb:flyway-database-postgresql")
  runtimeOnly("org.postgresql:postgresql")

  testImplementation("io.jsonwebtoken:jjwt-impl:0.13.0")
  testImplementation("io.jsonwebtoken:jjwt-jackson:0.13.0")
  testImplementation("org.wiremock:wiremock-standalone:3.13.2")
  testImplementation("org.springframework.security:spring-security-test")
  testImplementation("org.springframework.boot:spring-boot-starter-oauth2-client")
  testImplementation("net.javacrumbs.json-unit:json-unit-assertj:6.4.0")
  testImplementation("org.flywaydb:flyway-core")
  testImplementation("org.testcontainers:testcontainers-localstack:2.0.5")
  testImplementation("org.testcontainers:testcontainers-postgresql:2.0.5")
  testImplementation("io.opentelemetry:opentelemetry-sdk-testing:1.68.0")
  testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
  testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
  testImplementation("org.springframework.boot:spring-boot-starter-security-test")
  testImplementation("org.springframework.boot:spring-boot-jpa-test")
  testImplementation("org.springframework.boot:spring-boot-webtestclient")
  testImplementation("uk.gov.justice.service.hmpps:hmpps-kotlin-spring-boot-starter-test:3.1.0")
  testImplementation("org.jsoup:jsoup:1.24.1")
  testImplementation("uk.gov.justice.service.hmpps:hmpps-subject-access-request-test-support:2.10.0")
}

allOpen {
  annotations(
    "jakarta.persistence.Entity",
    "jakarta.persistence.MappedSuperclass",
    "jakarta.persistence.Embeddable",
  )
}

java {
  toolchain.languageVersion.set(JavaLanguageVersion.of(25))
}

kotlin {
  jvmToolchain(25)
}

tasks {
  register<PortForwardRDSTask>("portForwardRDS") {
    namespacePrefix = "hmpps-manage-adjudications-api"
  }

  register<PortForwardRedisTask>("portForwardRedis") {
    namespacePrefix = "hmpps-manage-adjudications-api"
  }

  register<RevealSecretsTask>("revealSecrets") {
    namespacePrefix = "hmpps-manage-adjudications-api"
  }

  withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile> {
    compilerOptions.jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_25
  }

  // Schema documentation helpers - see .github/workflows/schema-spy.yml. These build the database
  // and export the reference data for the data dictionary, and are not part of the normal suite.
  test {
    if (project.hasProperty("init-db")) {
      include("**/InitialiseDatabase.class", "**/ExportReferenceData.class")
      systemProperty("referenceDataOutput", project.findProperty("referenceDataOutput") ?: "reference-data.csv")
    } else {
      exclude("**/InitialiseDatabase.class", "**/ExportReferenceData.class")
    }
  }
}
