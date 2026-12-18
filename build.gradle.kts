plugins {
    kotlin("jvm") version "2.2.21"
    `java-library`
}
repositories { mavenCentral() }
dependencies { testImplementation("junit:junit:4.13.2") }
java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}
kotlin { compilerOptions.jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) }
