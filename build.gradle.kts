import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.spring.boot) apply false
}

val bootBom = libs.spring.boot.bom

subprojects {
    // "services" es solo una carpeta contenedora.
    if (childProjects.isNotEmpty()) return@subprojects

    apply(plugin = "java")
    apply(plugin = "org.springframework.boot")

    group = "com.eirp"
    version = "0.1.0"

    extensions.configure<JavaPluginExtension> {
        toolchain { languageVersion = JavaLanguageVersion.of(21) }
    }

    dependencies {
        "implementation"(platform(bootBom))
        "implementation"("org.springframework.boot:spring-boot-starter-webmvc")
        "implementation"("org.springframework.boot:spring-boot-starter-jdbc")
        "implementation"("org.springframework.boot:spring-boot-starter-flyway")
        "implementation"("org.springframework.boot:spring-boot-starter-rabbitmq")
        "implementation"("org.springframework.boot:spring-boot-starter-actuator")
        "implementation"("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
        "implementation"("org.springframework.boot:spring-boot-starter-opentelemetry")
        "implementation"(rootProject.libs.datasource.micrometer)
        "implementation"(rootProject.libs.opentelemetry.logback)
        "runtimeOnly"("org.flywaydb:flyway-database-oracle")
        "runtimeOnly"("com.oracle.database.jdbc:ojdbc17")
        "runtimeOnly"("io.micrometer:micrometer-registry-prometheus")

        "testImplementation"("org.springframework.boot:spring-boot-starter-test")
        "testImplementation"("org.springframework.boot:spring-boot-starter-webmvc-test")
        "testImplementation"("org.springframework.boot:spring-boot-starter-opentelemetry-test")
        "testImplementation"("io.opentelemetry:opentelemetry-sdk-testing")
        "testImplementation"("org.springframework.boot:spring-boot-testcontainers")
        "testImplementation"("org.testcontainers:testcontainers-oracle-free")
        "testImplementation"("org.testcontainers:testcontainers-rabbitmq")
        "testImplementation"("org.awaitility:awaitility")
        "testImplementation"(rootProject.libs.archunit)
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial"))
    }

    // El contrato entre servicios se empaqueta desde su única ubicación.
    tasks.named<ProcessResources>("processResources") {
        from(rootProject.file("contracts")) {
            include("*.schema.json")
            into("contracts")
        }
    }
    tasks.named<ProcessResources>("processTestResources") {
        from(rootProject.file("contracts/examples")) { into("contracts/examples") }
    }

    // Apoyo común a las pruebas (emisor de tokens). No llega al código de producción.
    extensions.getByType<SourceSetContainer>()["test"].java.srcDir(rootProject.file("testing/java"))

    // unitTest no necesita Docker; test ejecuta todo.
    val testSourceSet = extensions.getByType<SourceSetContainer>()["test"]
    tasks.register<Test>("unitTest") {
        description = "Pruebas que no necesitan Docker."
        group = "verification"
        testClassesDirs = testSourceSet.output.classesDirs
        classpath = testSourceSet.runtimeClasspath
        useJUnitPlatform { excludeTags("integration") }
    }
    tasks.named<Test>("test") { useJUnitPlatform() }
    tasks.withType<Test>().configureEach {
        maxHeapSize = "512m"
        testLogging {
            events("passed", "failed", "skipped")
            exceptionFormat = TestExceptionFormat.FULL
        }
    }
}
