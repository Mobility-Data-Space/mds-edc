plugins {
    application
    distribution
    `maven-publish`
    alias(libs.plugins.openapi.generator)
}

val edcGroupId = "org.eclipse.edc"

dependencies {
    runtimeOnly(libs.edc.boot.lib)
    runtimeOnly(libs.edc.runtime.core)
    runtimeOnly(libs.edc.participant.context.core)
    runtimeOnly(libs.edc.participant.context.config.core)
    runtimeOnly(libs.edc.participant.context.connector.classic.core)
    runtimeOnly(libs.edc.configuration.filesystem)
    runtimeOnly(libs.edc.http)
    runtimeOnly(libs.edc.api.core)
    runtimeOnly(libs.edc.auth.configuration)
    runtimeOnly(libs.edc.auth.delegated)
    runtimeOnly(libs.edc.auth.tokenbased)
    runtimeOnly(libs.edc.api.observability)
    runtimeOnly(libs.edc.version.api)
    runtimeOnly(libs.edc.security.core)
    runtimeOnly(libs.edc.token.core)
    runtimeOnly(libs.edc.oauth2.client)
    runtimeOnly(libs.edc.vault.hashicorp)

    runtimeOnly(libs.edc.sql.core)
    runtimeOnly(libs.edc.sql.pool.apache.commons)
    runtimeOnly(libs.edc.transaction.local)
    runtimeOnly(libs.edc.sql.lease)
    runtimeOnly(libs.edc.sql.lease.core)
    runtimeOnly(libs.edc.sql.bootstrapper)
    runtimeOnly(libs.postgres)

    implementation(project(":extensions:data-plane:data-plane-core"))
    implementation(project(":extensions:data-plane:data-plane-http"))
    implementation(project(":extensions:data-plane:data-plane-http-oauth2-core"))
    implementation(project(":extensions:data-plane:data-plane-iam"))
    implementation(project(":extensions:data-plane:data-plane-public-api-v2"))
    implementation(project(":extensions:data-plane:kafka:data-plane-kafka"))
    implementation(project(":extensions:data-plane:observer"))
    implementation(project(":extensions:data-plane:data-plane-signaling-sdk"))
    implementation(project(":extensions:data-plane:aws:data-plane-aws-s3"))
    implementation(project(":extensions:data-plane:azure:data-plane-azure-storage"))
    implementation(project(":extensions:data-plane:sql:accesstokendata-store-sql"))
    implementation(project(":extensions:data-plane:sql:controlplane-store-sql"))
    implementation(project(":extensions:data-plane:sql:data-plane-store-sql"))
    implementation(project(":extensions:data-plane:sql:observer-sql"))

    implementation(project(":extensions:database-schema-migration-connector"))
}

application {
    mainClass = "$edcGroupId.boot.system.runtime.BaseRuntime"
    // EDC loads the Hashicorp vault (and the SQL infrastructure) only when their feature is selected, otherwise it
    // silently falls back to the in-memory ones: select them by default, as this runtime is meant to run with them
    applicationDefaultJvmArgs = listOf("-Dedc.feature.persistence=postgres", "-Dedc.feature.vault=hashicorp")
}
