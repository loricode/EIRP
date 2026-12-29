dependencies {
    implementation(platform(libs.aws.bom))
    implementation(libs.aws.dynamodb) {
        // Se usa el cliente síncrono sobre HttpURLConnection; Netty y Apache sobran.
        exclude(group = "software.amazon.awssdk", module = "netty-nio-client")
        exclude(group = "software.amazon.awssdk", module = "apache-client")
        exclude(group = "software.amazon.awssdk", module = "apache5-client")
    }
    implementation(libs.aws.http)
    implementation(libs.json.schema)
}
