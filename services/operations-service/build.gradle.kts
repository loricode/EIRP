dependencies {
    implementation("org.springframework.boot:spring-boot-starter-security-oauth2-client")
    implementation("org.springframework.boot:spring-boot-starter-restclient")
}

// El catálogo se empaqueta desde su única ubicación.
tasks.processResources {
    from(rootProject.file("catalog")) { into("catalog") }
}
