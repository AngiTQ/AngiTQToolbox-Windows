plugins {
    alias(libs.plugins.kotlin.jvm)
}

kotlin {
    jvmToolchain(21)
}

dependencies {
    implementation(libs.kotlinx.coroutines.core)
    implementation(libs.zip4j)
    implementation(libs.commons.imaging)
    testImplementation(libs.junit)
}
