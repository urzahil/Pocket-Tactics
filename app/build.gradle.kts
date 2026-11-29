plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.google.devtools.ksp)
  alias(libs.plugins.androidx.room)
}

val debugKeystore: File = rootProject.file("debug.keystore")

android {
  namespace = "rocks.urzahil.pockettactics"
  // The current AndroidX libraries require compiling against API 37; targetSdk stays separate.
  compileSdk { version = release(37) { minorApiLevel = 2 } }

  defaultConfig {
    applicationId = "rocks.urzahil.pockettactics"
    minSdk = 24
    targetSdk = 36
    versionCode = 1
    versionName = "1.2.0"
  }

  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      // CI passes the alias as the KEY_ALIAS secret; "upload" keeps AI Studio builds working.
      keyAlias = System.getenv("KEY_ALIAS")?.takeIf { it.isNotBlank() } ?: "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }
    // A shared debug.keystore (gitignored) keeps debug builds installable over each other across
    // machines. Without it, AGP's own per-machine debug key is used, so a fresh clone still builds.
    if (debugKeystore.exists()) {
      create("debugConfig") {
        storeFile = debugKeystore
        storePassword = "android"
        keyAlias = "androiddebugkey"
        keyPassword = "android"
      }
    }
  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      signingConfigs.findByName("debugConfig")?.let { signingConfig = it }
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures { compose = true }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      // The migration tests build old database versions from the exported schemas.
      val schemaDir = "$projectDir/schemas"
      all { it.systemProperty("room.schemaDirectory", schemaDir) }
      // Show why a test failed, not just where, in CI's console log.
      all {
        it.testLogging {
          events("failed")
          exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        }
      }
      // Robolectric downloads its android-all jars from Maven Central at test time, outside of
      // Gradle's repositories. Route it through the same mirror CI uses (see settings.gradle.kts).
      val mirror = System.getenv("MAVEN_CENTRAL_MIRROR")?.takeIf { it.isNotBlank() }
      if (mirror != null) {
        all { it.systemProperty("robolectric.dependency.repo.url", mirror) }
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

// Exported schemas are checked in and used by the migration tests.
room { schemaDirectory("$projectDir/schemas") }

dependencies {
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  // The few icons beyond the core set are copied into ui/icons rather than pulling in the
  // extended set, whose thousands of icons slow down debug builds and test packaging.
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.okhttp)
  implementation(libs.zstd.jni) {
    artifact { type = "aar" }
  }
  ksp(libs.androidx.room.compiler)

  debugImplementation(libs.androidx.compose.ui.tooling)
  debugImplementation(libs.androidx.compose.ui.test.manifest)

  // The AAR's native libraries are Android-only; unit tests load the desktop JAR build instead.
  testImplementation(libs.zstd.jni)
  testImplementation(platform(libs.androidx.compose.bom))
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.test.core)
  testImplementation(libs.androidx.work.testing)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.okhttp.mockwebserver)
  testImplementation(libs.robolectric)
}
