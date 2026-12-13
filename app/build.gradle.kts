import java.util.Properties
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.TaskAction

plugins {
    alias(libs.plugins.agp.app)
    alias(libs.plugins.compose.compiler)
}

/** Contains presence/field names only: never serialize signing passwords into task inputs. */
abstract class ValidateReleaseSigningPolicy : DefaultTask() {
    @get:Input
    abstract val configuredFieldCount: Property<Int>

    @get:Input
    abstract val missingFieldNames: ListProperty<String>

    @get:Input
    abstract val allowDebugSigning: Property<Boolean>

    @TaskAction
    fun validate() {
        val missing = missingFieldNames.get()
        if (missing.isEmpty()) return
        if (configuredFieldCount.get() != 0) {
            throw GradleException(
                "Incomplete release signing configuration; missing: ${missing.joinToString()}. " +
                    "Debug signing cannot override a partial release configuration."
            )
        }
        if (!allowDebugSigning.get()) {
            throw GradleException(
                "Release artifacts require complete release signing configuration. " +
                    "For local/CI TEST artifacts only, explicitly pass -PallowDebugReleaseSigning=true. " +
                    "Unsigned or implicit debug-signed releases are not allowed."
            )
        }
        logger.warn("TEST ONLY: this release artifact uses the debug key; do not publish it as a release.")
    }
}

// Debug, unit tests and lint do not need release credentials. Validate presence only when
// producing a release artifact; never silently substitute a debug key or emit an unsigned APK.
val localProperties = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
fun signingValue(vararg names: String): String? =
    names.firstNotNullOfOrNull { localProperties.getProperty(it)?.takeUnless(String::isBlank) }
        ?: names.firstNotNullOfOrNull { System.getenv(it)?.takeUnless(String::isBlank) }
val storeFilePath = signingValue("STORE_FILE")
val storePasswordValue = signingValue("STORE_PASSWORD")
val keyAliasValue = signingValue("KEY_ALIAS")
val keyPasswordValue = signingValue("KEY_PASSWORD", "KEY_PWD")
val signingValues = mapOf(
    "STORE_FILE" to storeFilePath, "STORE_PASSWORD" to storePasswordValue,
    "KEY_ALIAS" to keyAliasValue, "KEY_PASSWORD (or KEY_PWD)" to keyPasswordValue,
)
val hasReleaseSigning = signingValues.values.all { it != null }
val hasAnyReleaseSigning = signingValues.values.any { it != null }
// Only the literal opt-in "true" permits a test release. Partial credentials never fall back.
val allowDebugReleaseSigning = providers.gradleProperty("allowDebugReleaseSigning")
    .map { it == "true" }.orElse(false)
val validateReleaseSigningPolicy = tasks.register<ValidateReleaseSigningPolicy>("validateReleaseSigningPolicy") {
    group = "verification"
    description = "Rejects unsigned/implicit debug-signed release artifacts (no credentials are logged)."
    configuredFieldCount.set(signingValues.values.count { it != null })
    missingFieldNames.set(signingValues.filterValues { it == null }.keys.toList())
    allowDebugSigning.set(allowDebugReleaseSigning)
}

// Gate final APK/AAB packaging as well as public release entry points. In particular, do NOT
// attach this to preReleaseBuild: lint and testReleaseUnitTest must work without release keys.
androidComponents.onVariants(androidComponents.selector().withBuildType("release")) { variant ->
    val suffix = variant.name.replaceFirstChar { it.uppercaseChar() }
    val artifactTasks = setOf(
        "assemble$suffix", "bundle$suffix", "install$suffix",
        "package$suffix", "package${suffix}Bundle", "sign${suffix}Bundle",
        "validateSigning$suffix",
    )
    tasks.configureEach {
        if (name in artifactTasks) dependsOn(validateReleaseSigningPolicy)
    }
}

android {
    namespace = "io.github.NotWayOut.MIUINavBar"
    compileSdk {
        // miuix 0.9.5 Android AARs require API 37.2 at build time.
        version = release(37) { minorApiLevel = 2 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.kangkkkkkkk.hypernavbar"
        minSdk = 31
        targetSdk = 35
        // 版本号默认值，可通过 -PversionCode / -PversionName 或环境变量 VERSION_CODE / VERSION_NAME 覆盖
        // versionCode 为内部版本号（整数），versionName 为外部展示版本号（字符串）
        versionCode = (project.findProperty("versionCode") as String?)?.toIntOrNull()
            ?: System.getenv("VERSION_CODE")?.toIntOrNull() ?: 7
        versionName = (project.findProperty("versionName") as String?)
            ?: System.getenv("VERSION_NAME") ?: "0.2.5"
        val buildTime = System.currentTimeMillis()
        buildConfigField("String", "BUILD_TIME", "\"$buildTime\"")
    }

    signingConfigs {
        if (hasReleaseSigning) {
            register("release") {
                storeFile = file(requireNotNull(storeFilePath))
                storePassword = storePasswordValue
                keyAlias = keyAliasValue
                keyPassword = keyPasswordValue
                storeType = "pkcs12"
                enableV1Signing = true
                enableV2Signing = true
                enableV3Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles("proguard-rules.pro")
            signingConfig = when {
                hasReleaseSigning -> signingConfigs["release"]
                !hasAnyReleaseSigning && allowDebugReleaseSigning.get() -> signingConfigs["debug"]
                // Configuring an unsigned variant keeps lint/tests usable. The artifact-task
                // guard above prevents producing it unless a signing mode was explicitly chosen.
                else -> null
            }
        }
        debug {
            isMinifyEnabled = false
            isShrinkResources = false
        }
    }

    buildFeatures {
        buildConfig = true
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
            excludes += setOf(
                "META-INF/*.kotlin_module",
                "META-INF/*.version",
                "META-INF/*.proto",
                "META-INF/DEPENDENCIES",
                "META-INF/LICENSE*",
                "META-INF/NOTICE*",
            )
        }
    }

    lint {
        abortOnError = true
        checkReleaseBuilds = true
    }
}

dependencies {
    compileOnly(libs.libxposed.api)
    implementation(libs.libxposed.service)
    implementation(libs.androidx.activity)
    implementation(libs.androidx.activity.compose)
    implementation(libs.miuix.ui)
    implementation(libs.miuix.preference)
    testImplementation(libs.junit)
    testImplementation(libs.org.json)
}
