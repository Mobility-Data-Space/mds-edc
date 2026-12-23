plugins {
    `java-library`
    `maven-publish`
}

dependencies {
    api(project(":extensions:data-plane:data-plane-spi"))
    implementation(project(":extensions:data-plane:data-plane-util"))

    implementation(libs.edc.core.spi)
    implementation(libs.edc.core.lib)

    implementation(libs.dataplane.sdk.core)
    implementation(libs.dataplane.sdk.jakarta.ee)
    implementation(libs.dataplane.sdk.oauth2.client.credentials)
    implementation(libs.dataplane.sdk.oauth2.token.exchange)
    implementation(libs.jakarta.ws.rs.api)

    testRuntimeOnly(libs.edc.jersey.core)
}
