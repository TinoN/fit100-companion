import java.io.File
import java.time.LocalDate
import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

/**
 * The day the app is built, on the build machine's calendar, as `yyyy-MM-dd`. A value source, so
 * the configuration cache never keeps an earlier day.
 */
abstract class BuildDate : ValueSource<String, ValueSourceParameters.None> {
    override fun obtain(): String = LocalDate.now().toString()
}

val buildDate: String = providers.of(BuildDate::class) {}.get()

/**
 * Release signing, read from a properties file outside the repository (`storeFile`,
 * `storePassword`, `keyAlias`, `keyPassword`) that the Gradle property `fit100.releaseSigning` or
 * the environment variable `FIT100_RELEASE_SIGNING` names. Without one the release build is left
 * unsigned; the keystore and its passwords are never part of the repository.
 */
val releaseSigning: Properties? =
    (providers.gradleProperty("fit100.releaseSigning").orNull ?: providers.environmentVariable("FIT100_RELEASE_SIGNING").orNull)
        ?.let { File(it) }
        ?.also { require(it.isFile) { "release signing properties not found: $it" } }
        ?.let { file -> Properties().apply { file.inputStream().use { load(it) } } }

android {
    namespace = "app.fit100companion"
    compileSdk = 37

    defaultConfig {
        applicationId = "app.fit100companion"
        minSdk = 26
        targetSdk = 37
        // The build day as yyyyMMdd, so every later build has a higher code; the name is the semantic version.
        versionCode = buildDate.replace("-", "").toInt()
        versionName = "1.2.0"
        buildConfigField("String", "BUILD_DATE", "\"$buildDate\"")
    }

    lint {
        // Timber comes in only through MapLibre and brings its lint checks along; the app logs
        // with android.util.Log on purpose and never uses Timber.
        disable += "LogNotTimber"
    }

    // The app sets its own English locale for dates, so no language may be split off a bundle.
    bundle {
        language {
            enableSplit = false
        }
    }

    signingConfigs {
        if (releaseSigning != null) {
            create("release") {
                storeFile = File(releaseSigning.getProperty("storeFile"))
                storePassword = releaseSigning.getProperty("storePassword")
                keyAlias = releaseSigning.getProperty("keyAlias")
                keyPassword = releaseSigning.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            if (releaseSigning != null) signingConfig = signingConfigs.getByName("release")
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

dependencies {
    implementation(project(":core:model"))
    implementation(project(":core:protocol"))
    implementation(project(":core:export"))
    implementation(project(":core:importer"))
    implementation(project(":core:data"))
    implementation(project(":core:heartrate"))
    implementation(project(":core:meditation"))
    implementation(project(":core:insights"))
    implementation(project(":core:sample"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.kotlinx.serialization.json)
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.maplibre.android)
    implementation(platform(libs.compose.bom))
    implementation(libs.compose.ui)
    implementation(libs.compose.ui.tooling.preview)
    implementation(libs.compose.material3)
    debugImplementation(libs.compose.ui.tooling)
    debugImplementation(libs.compose.ui.test.manifest)

    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(platform(libs.compose.bom))
    testImplementation(libs.compose.ui.test.junit4)
    testImplementation(libs.kotlin.test)
    testImplementation(testFixtures(project(":core:model")))
    testImplementation(testFixtures(project(":core:protocol")))
    testImplementation(testFixtures(project(":core:importer")))
    testImplementation(testFixtures(project(":core:heartrate")))
    testImplementation(testFixtures(project(":core:meditation")))
    testImplementation(libs.room.runtime)
    testImplementation(libs.androidx.test.core)
    testImplementation(libs.kotlinx.coroutines.test)
}
