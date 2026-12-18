plugins {
    `java-library`
    `maven-publish`
}

dependencies {
    implementation(libs.edc.core.spi)
    implementation(libs.edc.core.lib)

    implementation(libs.dataplane.sdk.core)
    implementation(libs.dataplane.sdk.postgresql)

    testImplementation(project(":extensions:database-schema-migration-connector"))
    testImplementation(libs.assertj)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.platform.launcher)
    testImplementation(testFixtures(libs.edc.sql.test.fixtures))
    testImplementation(testFixtures(libs.edc.junit))
}
