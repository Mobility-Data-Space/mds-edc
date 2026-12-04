plugins {
    application
    distribution
    `maven-publish`
    alias(libs.plugins.openapi.generator)
}

val edcGroupId = "org.eclipse.edc"

dependencies {
    runtimeOnly(libs.edc.identityhub.bom)
    runtimeOnly(libs.edc.identityhub.feature.sql.bom)
    runtimeOnly(libs.edc.vault.hashicorp)

    implementation(project(":extensions:identity-hub:database-schema-migration-wallet"))
    implementation(project(":extensions:identity-hub:super-user-seeder"))
}

application {
    mainClass = "$edcGroupId.boot.system.runtime.BaseRuntime"
    // EDC loads the SQL stores and the Hashicorp vault only when their feature is selected, otherwise it silently falls
    // back to in-memory stores and vault: select them by default, as this runtime is meant to run with them
    applicationDefaultJvmArgs = listOf("-Dedc.feature.persistence=postgres", "-Dedc.feature.vault=hashicorp")
}
