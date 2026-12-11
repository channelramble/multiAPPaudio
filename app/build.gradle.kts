import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

// Release signing comes from the environment (set by .github/workflows/release.yml). Without it,
// local release builds are simply left unsigned. A relative MMA_KEYSTORE is taken from the
// repository root, where ./gradlew is run, not from app/.
val releaseKeystore: String? = System.getenv("MMA_KEYSTORE")

// The version being worked on. A release takes its version from its tag instead
// (release.yml sets MMA_VERSION_NAME: v0.6.0-rc3 -> 0.6.0-rc3), which must be this version or a
// test build of it, so a tag can't ship under another version's name. Other builds are "-dev",
// plus the commit when CI builds them.
val baseVersion = "0.7.0"
val tagVersion: String? = System.getenv("MMA_VERSION_NAME")?.takeIf { it.isNotBlank() }
if (tagVersion != null && tagVersion.substringBefore('-') != baseVersion) {
    throw GradleException("Tag version $tagVersion doesn't match baseVersion $baseVersion in app/build.gradle.kts: update it first")
}

/**
 * 0.6.0-rc3 -> 600003 and 0.6.0 -> 600999, so each test build installs over the one before and
 * the release over all of them; "-dev" builds are rc0, below every test build.
 */
fun versionCodeOf(version: String): Int {
    val m = Regex("""(\d+)\.(\d+)\.(\d+)(?:-(?:rc(\d+)|(dev)))?""").matchEntire(version)
        ?: throw GradleException("Version $version isn't x.y.z or x.y.z-rcN")
    val (major, minor, patch, rc, dev) = m.destructured
    val stage = when {
        dev.isNotEmpty() -> 0
        rc.isEmpty() -> 999
        else -> rc.toInt().also { if (it !in 1..998) throw GradleException("rc$it is out of range (1-998)") }
    }
    if (minor.toInt() > 99 || patch.toInt() > 99) throw GradleException("Version $version: minor and patch must be under 100")
    return major.toInt() * 10_000_000 + minor.toInt() * 100_000 + patch.toInt() * 1_000 + stage
}

android {
    namespace = "io.github.channelramble.multiappaudio"
    compileSdk = 36

    defaultConfig {
        applicationId = "io.github.channelramble.multiappaudio"
        minSdk = 31
        // Not 37 yet. From 37, Android 17's audio hardening refuses the car helper's focus
        // requests while the helper runs from a background start (after a restart or an update),
        // until the app is opened (HardeningEnforcer in android17-release: isPreCinnamonBun; see
        // docs/RESEARCH.md 4.1). Before raising it, try the helper under
        // `adb shell cmd audio set-hardening 1`, which must print a "calling AudioManager" line
        // (Android 16's help says set-enable-hardening, which does nothing).
        targetSdk = 36
        versionName = tagVersion ?: ("$baseVersion-dev" + (System.getenv("GITHUB_SHA")?.take(7)?.let { "+$it" } ?: ""))
        versionCode = versionCodeOf(tagVersion ?: "$baseVersion-dev")
    }

    signingConfigs {
        if (releaseKeystore != null) {
            create("release") {
                storeFile = rootProject.file(releaseKeystore)
                storePassword = System.getenv("MMA_KEYSTORE_PASSWORD")
                keyAlias = System.getenv("MMA_KEY_ALIAS")
                keyPassword = System.getenv("MMA_KEY_PASSWORD")
            }
        }
    }

    buildTypes {
        // Debug builds install beside the release (own package and name), for trying changes on
        // a phone without touching the installed app.
        debug {
            // -PdevSuffix=.dev2 builds a second copy that installs beside the first, for tests
            // that need two apps playing (see SilentPlayerActivity).
            val suffix = (project.findProperty("devSuffix") as String?) ?: ".dev"
            applicationIdSuffix = suffix
            // -PdevLabel="Some Name" gives that copy another name, to see how a long one fits.
            manifestPlaceholders["devLabel"] = (project.findProperty("devLabel") as String?) ?: "MAA ${suffix.trimStart('.')}"
        }
        release {
            isMinifyEnabled = false
            if (releaseKeystore != null) signingConfig = signingConfigs.getByName("release")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // The unit tests cover plain bookkeeping; android.util.Log and friends just return defaults.
        unitTests.isReturnDefaultValues = true
    }

    lint {
        // CI runs lintDebug (build.yml, and release.yml before it builds). It fails on a call to an
        // API newer than minSdk without an SDK_INT check (NewApi), which would crash on Android 12
        // or 13, where nobody tests; InlinedApi warnings are listed in its report. Only these run
        // until a baseline is made for the rest: lint's own jars come from the network, so it
        // can't run in an offline build to make one. (DUMP and QUERY_ALL_PACKAGES are deliberate;
        // the manifest says so with tools:ignore.)
        checkOnly += setOf("NewApi", "InlinedApi")
        abortOnError = true
        // lintVitalRelease would only repeat the CI check and needs those jars too, which would
        // break offline release builds.
        checkReleaseBuilds = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    // Tests only: the app itself still ships with no dependencies.
    testImplementation("junit:junit:4.13.2")
}

// Files tests read from the source tree, which isn't on their classpath: DocsTest checks the
// README, the release notes and the others below against the code, and ScreenWindowsTest the
// themes (a style's items don't change R.jar). A change to one of them alone must re-run the
// tests, not count as up to date.
tasks.withType<Test>().configureEach {
    inputs.files(
        rootProject.file("README.md"),
        rootProject.file(".github/release-notes.md"),
        rootProject.file("docs/RESEARCH.md"),
        rootProject.file(".github/workflows/release.yml"),
        rootProject.file("app/build.gradle.kts"),
        rootProject.file("app/src/main/res/values/themes.xml"),
    )
        .withPropertyName("filesReadByTests")
        .withPathSensitivity(PathSensitivity.RELATIVE)
}
