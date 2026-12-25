import net.ltgt.gradle.errorprone.errorprone

plugins {
    alias(libs.plugins.errorprone) apply false
    alias(libs.plugins.spotless)
}

repositories {
    mavenCentral()
}

spotless {
    format("misc") {
        target("*.md", "*.kts", "docs/*.md", "gradle/*", "scripts/*", "mandatum-*/*.kts", "mandatum-web/src/main/resources/**/*.html",
            "mandatum-web/src/main/resources/**/*.css", "mandatum-web/src/main/resources/**/*.js", "mandatum-*/src/main/resources/*.yaml", ".github/**/*.yml")
        trimTrailingWhitespace()
        leadingTabsToSpaces()
        endWithNewline()
    }
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "com.diffplug.spotless")
    apply(plugin = "net.ltgt.errorprone")

    repositories {
        mavenCentral()
    }

    extensions.configure<JavaPluginExtension> {
        toolchain {
            languageVersion = JavaLanguageVersion.of(21)
        }
    }

    dependencies {
        "compileOnly"(rootProject.libs.lombok)
        "annotationProcessor"(rootProject.libs.lombok)
        "errorprone"(rootProject.libs.errorprone.core)
    }

    tasks.withType<JavaCompile>().configureEach {
        options.compilerArgs.add("-Werror")
        options.errorprone {
            disableWarningsInGeneratedCode = true
            disable("BadImport", "ImmutableEnumChecker", "LongDoubleConversion", "NonApiType")
        }
    }

    extensions.configure<com.diffplug.gradle.spotless.SpotlessExtension> {
        java {
            target("src/*/java/**/*.java")
            eclipse().configFile(rootProject.file("gradle/eclipse-formatter.prefs"))
            importOrder("java|javax", "", "mandatum", "lombok", "\\#")
            removeUnusedImports()
            trimTrailingWhitespace()
            endWithNewline()
        }
    }
}
