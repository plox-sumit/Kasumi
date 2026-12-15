import kotlin.math.roundToInt

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
}

// Keep the editable cubes in source. Pack their six decimal places exactly, with the
// three bytes of each channel delta in separate planes so APK compression works well.
val packedAssets = tasks.register<Sync>("packCameraAssets") {
    val assets = layout.projectDirectory.dir("src/main/assets").asFile
    val cubes = fileTree(assets) { include("**/*.cube") }
    from(assets) { exclude("**/*.cube") }
    into(layout.buildDirectory.dir("generated/cameraAssets"))
    inputs.files(cubes)
    doLast {
        for (cube in cubes) {
            val count = 33 * 33 * 33 * 3
            val bytes = ByteArray(count * 3)
            val previous = IntArray(3)
            var i = 0
            cube.forEachLine { line ->
                if (line.firstOrNull()?.isDigit() == true) {
                    for (token in line.trim().split(' ')) {
                        val value = (token.toDouble() * 1_000_000).roundToInt()
                        require(value / 1_000_000f == token.toFloat() && value in 0..1_000_000)
                        val delta = value - previous[i % 3]
                        previous[i % 3] = value
                        for (plane in 0..2) bytes[plane * count + i] = (delta shr (8 * plane)).toByte()
                        i++
                    }
                }
            }
            require(i == count) { "Unexpected grid in $cube" }
            val target = destinationDir.resolve(cube.relativeTo(assets).path.removeSuffix(".cube") + ".lut")
            target.parentFile.mkdirs()
            target.writeBytes(bytes)
        }
    }
}

android {
    sourceSets["main"].assets.directories.apply {
        clear()
        add("build/generated/cameraAssets")
    }
    sourceSets["androidTest"].assets.directories.add("src/main/assets")
    namespace = "dev.kasumi.camera"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    defaultConfig {
        applicationId = "dev.kasumi.camera"
        minSdk = 31
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"))
            // A personal app. Using the debug key lets a release build update a debug build and keep its data.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }
}

tasks.named("preBuild") { dependsOn(packedAssets) }

dependencies {
    implementation(libs.camera.camera2)
    implementation(libs.camera.lifecycle)

    implementation(platform(libs.compose.bom))
    implementation(libs.compose.foundation)
    implementation(libs.compose.ui)
    implementation(libs.activity.compose)
    implementation(libs.lifecycle.runtime.compose)
    implementation(libs.exifinterface)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.test.runner)
    androidTestImplementation(libs.androidx.test.core)
}
