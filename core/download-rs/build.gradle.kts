plugins {
    alias(mihonx.plugins.android.library)
    alias(mihonx.plugins.spotless)

    alias(libs.plugins.metro)
}

android {
    namespace = "mihon.core.downloadrs"

    defaultConfig {
        consumerProguardFiles("consumer-proguard.pro")
    }

    sourceSets {
        getByName("main").kotlin.directories.add("build/generated/uniffi/kotlin")
    }
}

dependencies {
    api(sylibs.jna) {
        artifact {
            type = "aar"
        }
    }
    api(libs.kotlinx.coroutines.core)
    api(libs.logcat)

    implementation(libs.androidx.annotation)
    implementation(libs.metro.runtime)
}
