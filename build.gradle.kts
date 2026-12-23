buildscript {
    dependencies { classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.5.0") }
}
plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
}

allprojects {
    // For checkouts on a network share; see the README.
    providers.gradleProperty("mailfast.buildDir").orNull?.let { layout.buildDirectory = file("$it/${project.name}") }
}
