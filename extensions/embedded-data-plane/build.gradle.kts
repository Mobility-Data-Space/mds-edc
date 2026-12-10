plugins {
    `java-library`
    `maven-publish`
}

dependencies {
    api(libs.edc.core.spi)
    api(project(":extensions:data-plane:data-plane-spi"))
    api(libs.edc.control.plane.spi)

    implementation(project(":extensions:data-plane:data-plane-util"))
    implementation(libs.edc.data.plane.signaling.core)

    testImplementation(libs.edc.junit)
}
