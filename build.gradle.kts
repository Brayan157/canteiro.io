import org.gradle.api.plugins.quality.Checkstyle
import org.gradle.testing.jacoco.tasks.JacocoCoverageVerification
import org.gradle.testing.jacoco.tasks.JacocoReport

plugins {
	java
	jacoco
	checkstyle
	id("org.springframework.boot") version "4.1.0"
	id("io.spring.dependency-management") version "1.1.7"
}

group = "com.renovar"
version = "0.0.1-SNAPSHOT"

// Lets local validation avoid a OneDrive-locked default build directory without
// changing the normal output location used by developers and CI. A local,
// ignored gradle.properties may use LOCAL_APP_DATA to place generated classes
// outside OneDrive on Windows.
providers.gradleProperty("buildOutputDir").orNull?.let { configuredOutputDirectory ->
	val outputDirectory = if (configuredOutputDirectory == "LOCAL_APP_DATA") {
		val localAppData = System.getenv("LOCALAPPDATA")
			?: error("LOCALAPPDATA must be available when buildOutputDir=LOCAL_APP_DATA")
		File(localAppData, "CanteiroIO/build")
	} else {
		file(configuredOutputDirectory)
	}
	layout.buildDirectory.set(outputDirectory)
}

java {
	toolchain {
		languageVersion = JavaLanguageVersion.of(21)
	}
}

repositories {
	mavenCentral()
}

dependencies {
	implementation("org.springframework.boot:spring-boot-starter-data-jpa")
	implementation("org.springframework.boot:spring-boot-starter-flyway")
	implementation("org.springframework.boot:spring-boot-starter-json")
	implementation("org.springframework.boot:spring-boot-starter-mail")
	implementation("org.springframework.boot:spring-boot-starter-security")
	implementation("org.springframework.security:spring-security-oauth2-jose")
	implementation("org.springframework.security:spring-security-oauth2-resource-server")
	implementation("org.springframework.boot:spring-boot-starter-validation")
	implementation("org.springframework.boot:spring-boot-starter-webmvc")
	implementation("org.flywaydb:flyway-database-postgresql")
	implementation("org.springdoc:springdoc-openapi-starter-webmvc-ui:3.1.0")
	implementation("org.apache.poi:poi-ooxml:5.5.1")
	implementation("org.apache.pdfbox:pdfbox:3.0.8")
	implementation("com.google.zxing:core:3.5.3")
	implementation("com.google.zxing:javase:3.5.3")
	implementation(platform("software.amazon.awssdk:bom:2.60.3"))
	implementation("software.amazon.awssdk:s3") {
		// Usa o cliente HTTP da JDK (url-connection) no lugar do Apache/Netty.
		exclude(group = "software.amazon.awssdk", module = "apache-client")
		exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
	}
	implementation("software.amazon.awssdk:url-connection-client")
	compileOnly("org.projectlombok:lombok")
	developmentOnly("org.springframework.boot:spring-boot-devtools")
	runtimeOnly("org.postgresql:postgresql")
	annotationProcessor("org.projectlombok:lombok")
	testImplementation("org.springframework.boot:spring-boot-starter-data-jpa-test")
	testImplementation("org.springframework.boot:spring-boot-starter-flyway-test")
	testImplementation("org.springframework.boot:spring-boot-starter-security-test")
	testImplementation("org.springframework.boot:spring-boot-starter-validation-test")
	testImplementation("org.springframework.boot:spring-boot-starter-webmvc-test")
	testImplementation("org.springframework.boot:spring-boot-testcontainers")
	testImplementation("org.testcontainers:testcontainers-junit-jupiter")
	testImplementation("org.testcontainers:testcontainers-postgresql")
	testCompileOnly("org.projectlombok:lombok")
	testRuntimeOnly("org.junit.platform:junit-platform-launcher")
	testAnnotationProcessor("org.projectlombok:lombok")
}

tasks.withType<Test> {
	useJUnitPlatform()
	// Muitos contextos Spring em cache (propriedades de teste diferentes) passam do heap padrão.
	maxHeapSize = "3g"
	jvmArgs("-Djdk.attach.allowAttachSelf=true")
}

checkstyle {
	toolVersion = "10.26.1"
	configFile = file("config/checkstyle/checkstyle.xml")
	isIgnoreFailures = false
}

tasks.withType<Checkstyle> {
	reports {
		xml.required.set(true)
		html.required.set(true)
	}
}

jacoco {
	toolVersion = "0.8.13"
}

tasks.withType<JacocoReport> {
	dependsOn(tasks.test)
	reports {
		xml.required.set(true)
		html.required.set(true)
	}
}

tasks.withType<JacocoCoverageVerification> {
	dependsOn(tasks.test)
	violationRules {
		rule {
			limit {
				counter = "INSTRUCTION"
				value = "COVEREDRATIO"
				minimum = "0.15".toBigDecimal()
			}
		}
	}
}

tasks.check {
	dependsOn(tasks.jacocoTestCoverageVerification)
}
