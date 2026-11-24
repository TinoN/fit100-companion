plugins {
    alias(libs.plugins.kotlin.jvm)
    `java-test-fixtures`
}

kotlin {
    jvmToolchain(17)
}

// The meditation timer, apart from Android: the plan and its gongs, the running sit, and what
// the sits add up to. A sit records the heart rate only through core:heartrate's live monitor,
// over its own connection to the watch's standard Heart Rate Service; it never touches the sync.
dependencies {
    api(project(":core:model"))
    api(project(":core:heartrate"))
    api(libs.kotlinx.coroutines.core)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(testFixtures(project(":core:heartrate")))
    testFixturesImplementation(libs.kotlinx.coroutines.core)
}
