plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

dependencies {
    api(project(":core:model"))
    testImplementation(libs.kotlin.test)
    // Test-only: Garmin's reference FIT encoder writes the FIT fixtures, independent of the decoder under test.
    testFixturesImplementation(libs.garmin.fit)
    testImplementation(libs.garmin.fit)
}
