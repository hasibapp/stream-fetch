// Top-level build file where you can add configuration options common to all sub-projects/modules.
// AGP 9 has built-in Kotlin; pin KGP 2.5.0 so Kotlin 2.5 dependencies resolve cleanly.
buildscript {
  repositories {
    google()
    mavenCentral()
  }
  dependencies {
    classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0")
  }
}

plugins {
  alias(libs.plugins.android.application) apply false
}
