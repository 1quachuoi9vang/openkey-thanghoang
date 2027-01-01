plugins {
    kotlin("jvm")
}

kotlin {
    jvmToolchain(17)
    compilerOptions {
        freeCompilerArgs.add("-opt-in=kotlin.ExperimentalUnsignedTypes")
    }
}

dependencies {
    testImplementation("org.junit.jupiter:junit-jupiter:5.10.2")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

tasks.withType<Test> {
    useJUnitPlatform()
}

val replayTest by tasks.registering(Test::class) {
    description = "Runs the whole suite with each word rebuilt from its key log."
    group = "verification"
    testClassesDirs = sourceSets.test.get().output.classesDirs
    classpath = sourceSets.test.get().runtimeClasspath
    mustRunAfter(tasks.test)
    systemProperty("junit.jupiter.extensions.autodetection.enabled", "true")
}

tasks.check { dependsOn(replayTest) }
