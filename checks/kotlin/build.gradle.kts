plugins {
    kotlin("jvm") version "2.3.20"
    application
}

repositories { mavenCentral() }

dependencies {
    implementation("net.java.dev.jna:jna:5.17.0")
    implementation("org.apache.groovy:groovy-json:4.0.24")
}

kotlin.sourceSets["main"].kotlin.srcDir("../../generated/kotlin")

application {
    mainClass = "CheckKt"
    applicationDefaultJvmArgs = listOf("-Djna.library.path=${file("../../target/release")}")
}
