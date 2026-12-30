import org.gradle.api.tasks.testing.logging.TestExceptionFormat

plugins {
    alias(libs.plugins.spring.boot) apply false
}

val bootBom = libs.spring.boot.bom
val cloudBom = libs.spring.cloud.bom

subprojects {
    // "services" es solo una carpeta contenedora.
    if (childProjects.isNotEmpty()) return@subprojects

    apply(plugin = "java")
    apply(plugin = "org.springframework.boot")

    group = "com.eirp"
    version = "0.6.0"

    extensions.configure<JavaPluginExtension> {
        toolchain { languageVersion = JavaLanguageVersion.of(21) }
    }

    // La versión que muestra /actuator/info. Sin la hora, para que compilar dos veces lo mismo dé el mismo resultado.
    extensions.configure<org.springframework.boot.gradle.dsl.SpringBootExtension> {
        buildInfo { excludes.add("time") }
    }

    // config-server debe poder arrancar sin nada más: no valida tokens ni envía telemetría.
    val platformService = name != "config-server"
    val dataService = platformService && name != "api-gateway"

    dependencies {
        "implementation"(platform(bootBom))
        "implementation"(platform(cloudBom))
        "implementation"("org.springframework.boot:spring-boot-starter-webmvc")
        "implementation"("org.springframework.boot:spring-boot-starter-actuator")

        "testImplementation"("org.springframework.boot:spring-boot-starter-test")
        "testImplementation"("org.springframework.boot:spring-boot-starter-webmvc-test")
        "testRuntimeOnly"("org.junit.platform:junit-platform-launcher")
    }

    if (platformService) {
        dependencies {
            "implementation"("org.springframework.boot:spring-boot-starter-security-oauth2-resource-server")
            "implementation"("org.springframework.boot:spring-boot-starter-opentelemetry")
            "implementation"("org.springframework.cloud:spring-cloud-starter-config")
            "implementation"(rootProject.libs.opentelemetry.logback)
            "runtimeOnly"("io.micrometer:micrometer-registry-prometheus")

            "testImplementation"("org.springframework.boot:spring-boot-starter-opentelemetry-test")
            "testImplementation"("io.opentelemetry:opentelemetry-sdk-testing")
            "testImplementation"("org.awaitility:awaitility")
        }
        // Apoyo común a las pruebas (emisor de tokens). No llega al código de producción.
        extensions.getByType<SourceSetContainer>()["test"].java.srcDir(rootProject.file("testing/java"))
    }

    if (dataService) {
        dependencies {
            "implementation"("org.springframework.boot:spring-boot-starter-jdbc")
            "implementation"("org.springframework.boot:spring-boot-starter-flyway")
            "implementation"("org.springframework.boot:spring-boot-starter-rabbitmq")
            "implementation"(rootProject.libs.datasource.micrometer)
            "runtimeOnly"("org.flywaydb:flyway-database-oracle")
            "runtimeOnly"("com.oracle.database.jdbc:ojdbc17")

            "testImplementation"("org.springframework.boot:spring-boot-testcontainers")
            "testImplementation"("org.testcontainers:testcontainers-oracle-free")
            "testImplementation"("org.testcontainers:testcontainers-rabbitmq")
            "testImplementation"(rootProject.libs.archunit)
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
    }

    tasks.withType<JavaCompile>().configureEach {
        options.encoding = "UTF-8"
        options.compilerArgs.addAll(listOf("-parameters", "-Xlint:all,-processing,-serial"))
    }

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
        // Las pruebas usan los valores incluidos en cada servicio.
        environment("CONFIG_ENABLED", "false")
        testLogging {
            events("passed", "failed", "skipped")
            exceptionFormat = TestExceptionFormat.FULL
        }
    }
}

// La consola no es Java, pero sus pruebas se ejecutan con el mismo comando. Necesitan Node.js 24, no Docker.
val npm = if (System.getProperty("os.name").startsWith("Windows")) "npm.cmd" else "npm"
val consoleChecks = listOf("server", "app").map { part ->
    val directory = file("console/$part")
    val install = tasks.register<Exec>("console${part.replaceFirstChar(Char::uppercase)}Install") {
        workingDir = directory
        commandLine(npm, "ci", "--ignore-scripts", "--no-audit", "--no-fund")
        inputs.files("console/$part/package.json", "console/$part/package-lock.json")
        outputs.file("console/$part/node_modules/.package-lock.json")
    }
    tasks.register<Exec>("console${part.replaceFirstChar(Char::uppercase)}Check") {
        description = "Tipos y pruebas de console/$part."
        group = "verification"
        dependsOn(install)
        workingDir = directory
        commandLine(npm, "run", "check")
    }
}
for (name in listOf("unitTest", "test")) {
    tasks.register(name) { dependsOn(consoleChecks) }
}
