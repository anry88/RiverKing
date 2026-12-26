import java.security.MessageDigest

buildscript {
    repositories { mavenCentral() }
    dependencies {
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:1.9.23")
        classpath("org.jetbrains.kotlin:kotlin-serialization:1.9.23")
    }
}

plugins {
    application
}

apply(plugin = "org.jetbrains.kotlin.jvm")
apply(plugin = "org.jetbrains.kotlin.plugin.serialization")

repositories { mavenCentral() }

val ktorVersion = "2.3.11"
val exposedVersion = "0.53.0"

dependencies {
    // Ktor server
    implementation("io.ktor:ktor-server-netty:$ktorVersion")
    implementation("io.ktor:ktor-server-core:$ktorVersion")
    implementation("io.ktor:ktor-server-content-negotiation:$ktorVersion")
    implementation("io.ktor:ktor-serialization-kotlinx-json:$ktorVersion")
    implementation("io.ktor:ktor-server-cors:$ktorVersion")
    implementation("io.ktor:ktor-server-double-receive:$ktorVersion")
    implementation("io.ktor:ktor-server-sessions:$ktorVersion")

    // (optional) Ktor client for Bot API
    implementation("io.ktor:ktor-client-cio:$ktorVersion")
    implementation("io.ktor:ktor-client-content-negotiation:$ktorVersion")

    // Logging
    implementation("ch.qos.logback:logback-classic:1.5.6")

    // Exposed + database drivers
    implementation("org.jetbrains.exposed:exposed-core:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-dao:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-jdbc:$exposedVersion")
    implementation("org.jetbrains.exposed:exposed-java-time:$exposedVersion")
    implementation("com.zaxxer:HikariCP:5.1.0")
    implementation("org.xerial:sqlite-jdbc:3.46.0.0")
    implementation("org.postgresql:postgresql:42.7.4")

    implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.6.3")
    implementation("com.twelvemonkeys.imageio:imageio-webp:3.13.1")
    implementation("de.mkammerer:argon2-jvm:2.12")
    implementation("com.google.api-client:google-api-client:2.7.0")
    implementation("com.google.http-client:google-http-client-gson:1.45.0")
    implementation("com.google.auth:google-auth-library-oauth2-http:1.30.1")

    testImplementation(kotlin("test"))
    testImplementation("io.ktor:ktor-server-test-host:$ktorVersion")
    testImplementation(project(path = ":gameplay-stub", configuration = "testApiElements"))
}

application {
    mainClass.set("app.ApplicationKt")
    applicationDefaultJvmArgs = listOf(
        "-Xms256m",
        "-Xmx1024m",
        "-XX:+UseG1GC",
    )
}

tasks.withType<JavaCompile>().configureEach {
    sourceCompatibility = "17"
    targetCompatibility = "17"
}

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().configureEach {
    kotlinOptions.jvmTarget = "17"
}

tasks.withType<Jar> {
    manifest { attributes["Main-Class"] = "app.ApplicationKt" }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
    from(configurations.runtimeClasspath.get().map { if (it.isDirectory) it else zipTree(it) })
    archiveFileName.set("riverking-all.jar")
}

// Docker/HDC package checked-in browser outputs without requiring Node or network access.
val verifyWebBuild by tasks.registering {
    val manifest = layout.projectDirectory.file("src/main/web-build/artifact-checksums.txt")
    inputs.file(manifest)
    doLast {
        val root = layout.projectDirectory.asFile.toPath().normalize()
        manifest.asFile.readLines().filter { it.isNotBlank() }.forEach { line ->
            val (expected, relative) = line.split("  ", limit = 2)
            val file = root.resolve(relative).normalize()
            check(file.startsWith(root) && file.toFile().isFile) {
                "Missing web-build input or output: $relative"
            }
            val actual = MessageDigest.getInstance("SHA-256")
                .digest(file.toFile().readBytes()).joinToString("") { "%02x".format(it) }
            check(actual == expected) {
                "Stale web build: $relative. Run npm ci and npm run build in src/main/web-build."
            }
        }
    }
}
tasks.processResources {
    dependsOn(verifyWebBuild)
    from(layout.projectDirectory.file("shared/fish-catalog/fish-names-ru.json"))
    exclude("webapp/assets/originals/**")
}
