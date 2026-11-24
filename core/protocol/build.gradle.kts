plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlin.test)
    testImplementation(testFixtures(project(":core:model")))
    testFixturesApi(testFixtures(project(":core:model")))
    testImplementation(libs.kotlinx.coroutines.test)
}
