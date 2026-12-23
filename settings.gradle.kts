plugins {
    id("org.gradle.toolchains.foojay-resolver-convention") version "1.0.0"
}

rootProject.name = "mandatum"
include("mandatum-engine", "mandatum-server", "mandatum-web")
