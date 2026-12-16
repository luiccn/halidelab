@file:OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)

plugins {
  alias(libs.plugins.kotlin.multiplatform)
  alias(libs.plugins.kotlin.serialization)
}

kotlin {
  jvmToolchain(17)
  jvm()

  wasmJs {
    outputModuleName.set("halidelab-engine")
    browser {
      webpackTask {
        mainOutputFileName.set("halidelab-engine.js")
      }
    }
    binaries.executable()
  }

  sourceSets {
    val commonMain by getting {
      dependencies {
        implementation(libs.kotlinx.serialization.json)
      }
    }
    val jvmTest by getting {
      dependencies {
        implementation(libs.junit)
      }
    }
  }
}
