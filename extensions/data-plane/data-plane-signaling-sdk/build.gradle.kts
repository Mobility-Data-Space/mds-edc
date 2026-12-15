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
}
