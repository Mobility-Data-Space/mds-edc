plugins {
    `java-test-fixtures`
}

dependencies {
    testImplementation(libs.edc.boot.lib)
    testImplementation(libs.edc.junit)
    testImplementation(project(":extensions:data-plane:data-plane-spi"))
    testImplementation(testFixtures(libs.edc.core.lib))
    testImplementation(testFixtures(libs.edc.management.api.test.fixtures))

    testImplementation(libs.assertj)
    testImplementation(libs.awaitility)
    testImplementation(libs.aws.iam)
    testImplementation(libs.aws.s3)
    testImplementation(libs.azure.storage.blob)
    testImplementation(libs.dcp.tck)
    testImplementation(libs.dsp.tck)
    testImplementation(libs.dps.tck)
    testImplementation(libs.edc.holder.credential.request.spi)
    testImplementation(libs.edc.identity.hub.spi)
    testImplementation(libs.jose4j)
    testImplementation(libs.junit.jupiter)
    testImplementation(libs.junit.platform.launcher)
    testImplementation(libs.kafka.clients)
    testImplementation(libs.keycloak.admin.client)
    testImplementation(libs.wiremock)
    testImplementation(libs.rest.assured)
    testImplementation(libs.rest.assured.json.path)
    testImplementation(libs.postgres)
    testImplementation(libs.testcontainers.localstack)
    testImplementation(libs.testcontainers.kafka)
    testImplementation(libs.testcontainers.postgresql)
    testImplementation(libs.testcontainers.vault)

    testCompileOnly(project(":launchers:connector-inmemory"))
    testCompileOnly(project(":launchers:connector-inmemory-dcp"))
    testCompileOnly(project(":launchers:connector-tck"))
    testCompileOnly(project(":launchers:connector-vault-postgresql"))
    testCompileOnly(project(":launchers:connector-vault-postgresql-dcp"))
    testCompileOnly(project(":launchers:wallet"))
    testCompileOnly(project(":launchers:data-plane-standalone"))

    testFixturesApi(libs.bouncycastle.bcpkix)
    testFixturesApi(libs.nimbus.jwt)
}

tasks.test {
    inputs.file(rootProject.file("docs/usage/mds_features/mds_vocabulary_semantics.md"))
}

tasks.named("slowTests") {
    // the CEL expressions that the vanilla control plane registers
    inputs.file(rootProject.file("docs/deployment/mds_cel_expressions.md"))
    // the MDS contexts that the vanilla control plane caches, and the asset schema it validates assets with
    inputs.dir(rootProject.file("extensions/management-jsonld-context/src/main/resources/document"))
    inputs.file(rootProject.file("docs/deployment/mds_asset_schema.json"))
    // the distributions the docker images are built from
    listOf("connector-inmemory", "connector-inmemory-dcp", "connector-vault-postgresql", "connector-vault-postgresql-dcp", "data-plane-standalone", "wallet")
        .forEach { dependsOn(":launchers:$it:distTar") }
}
