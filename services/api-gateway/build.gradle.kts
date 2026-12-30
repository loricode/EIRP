dependencies {
    implementation("org.apache.httpcomponents.client5:httpclient5")
    implementation("org.springframework.cloud:spring-cloud-starter-gateway-server-webmvc")
    implementation(libs.resilience4j.circuitbreaker)
    implementation(libs.resilience4j.bulkhead)
    implementation(libs.resilience4j.micrometer)
    implementation(libs.bucket4j)
    implementation("com.github.ben-manes.caffeine:caffeine")
}
