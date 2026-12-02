plugins {
    java
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management)
}

// Every dependency/plugin version (incl. the LangChain4j, OpenTelemetry and GraalVM Polyglot pins
// and their rationale) lives in gradle/libs.versions.toml. Captured here because inside
// `subprojects {}` the `libs` accessor would resolve against each subproject instead.
val catalog = libs

allprojects {
    group = "com.platform"
    version = "0.1.0-SNAPSHOT"

    repositories {
        mavenCentral()
    }
}

subprojects {
    apply(plugin = "java")
    apply(plugin = "io.spring.dependency-management")

    java {
        toolchain {
            languageVersion.set(JavaLanguageVersion.of(21))
        }
    }

    the<io.spring.gradle.dependencymanagement.dsl.DependencyManagementExtension>().apply {
        imports {
            mavenBom(catalog.spring.boot.dependencies.get().toString())
        }
    }

    dependencies {
        "compileOnly"(catalog.lombok)
        "annotationProcessor"(catalog.lombok)
        "testImplementation"(catalog.junit.jupiter)
        "testRuntimeOnly"(catalog.junit.platform.launcher)
    }

    tasks.withType<JavaCompile> {
        // Spring MVC resolves @PathVariable/@RequestParam names via reflection when no explicit
        // name is given on the annotation (e.g. `@PathVariable UUID orgId`); without -parameters
        // that reflection has nothing to read and every such endpoint 500s at request time with
        // "Name for argument of type [UUID] not specified" - found by actually exercising
        // ProjectController's create endpoint end-to-end, not by inspection. Spring Boot's own
        // Gradle plugin sets this automatically, but only for modules that apply it directly
        // (only platform-bootstrap does); every other module needs it set explicitly here so the
        // same class of bug can't resurface in a controller built in a different module later.
        options.compilerArgs.add("-parameters")
    }

    tasks.withType<Test> {
        useJUnitPlatform()
    }
}
