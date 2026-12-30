dependencies {
    implementation("org.springframework.cloud:spring-cloud-config-server")
    implementation("org.springframework.boot:spring-boot-starter-security")
}

// Las pruebas leen estos archivos: sin declararlos, Gradle daría por bueno un resultado anterior.
tasks.withType<Test>().configureEach {
    inputs.dir(rootProject.file("config"))
    inputs.files(fileTree(rootProject.file("services")) { include("*/src/main/resources/application.yaml") })
}
