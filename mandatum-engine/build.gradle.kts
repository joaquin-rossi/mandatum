plugins {
    `java-library`
    jacoco
    alias(libs.plugins.jmh)
}

dependencies {
    testImplementation(libs.junit.jupiter)

    testRuntimeOnly("org.junit.platform:junit-platform-launcher")

    runtimeOnly(libs.sqlite.jdbc)
}

jacoco {
    toolVersion = libs.versions.jacoco.get()
}

tasks.test {
    useJUnitPlatform()
    finalizedBy(tasks.jacocoTestReport)
}

tasks.jacocoTestReport {
    reports {
        csv.required = true
    }
}

tasks.check {
    dependsOn(tasks.compileJmhJava)
}

jmh {
    jmhVersion = libs.versions.jmh
    resultFormat = "JSON"
}
