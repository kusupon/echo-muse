import java.util.Properties

plugins {
    id("com.android.application")
}

val museGadgetSdkVersion = "v0.1.0"

// Android's MediaPlayer checks this policy before opening a DLNA stream.
abstract class DlnaNetworkConfig : DefaultTask() {
    @get:Input abstract val host: Property<String>
    @get:OutputDirectory abstract val resources: DirectoryProperty

    @TaskAction
    fun generate() {
        val address = host.get().trim()
        require(address.matches(Regex("[a-zA-Z0-9-]+([.][a-zA-Z0-9-]+)*"))) {
            "dlnaHttpHost must be a host name or IPv4 address without scheme or port"
        }
        val file = resources.file("xml/dlna_network_security.xml").get().asFile
        file.parentFile.mkdirs()
        file.writeText("""
            <network-security-config>
                <base-config cleartextTrafficPermitted="false" />
                <domain-config cleartextTrafficPermitted="true">
                    <domain includeSubdomains="false">$address</domain>
                </domain-config>
            </network-security-config>
        """.trimIndent())
    }
}

val localSettings = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.exists()) file.inputStream().use { load(it) }
}
androidComponents.onVariants { variant ->
    val name = variant.name.replaceFirstChar { it.uppercase() }
    val dlnaNetworkConfig = tasks.register<DlnaNetworkConfig>("generate${name}DlnaNetworkConfig") {
        host.set(providers.gradleProperty("dlnaHttpHost")
            .orElse(localSettings.getProperty("dlnaHttpHost", "homeassistant.local")))
    }
    variant.sources.res?.addGeneratedSourceDirectory(dlnaNetworkConfig, DlnaNetworkConfig::resources)
}

android {
    namespace = "jp.nuits.echomuse"
    compileSdk = 35

    defaultConfig {
        applicationId = "jp.nuits.echomuse"
        minSdk = 30
        targetSdk = 34
        versionCode = 1
        versionName = "0.1.0"
        buildConfigField("String", "MUSE_GADGET_SDK_VERSION", "\"$museGadgetSdkVersion\"")
    }

    buildFeatures {
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
        unitTests.isIncludeAndroidResources = true
    }

    lint {
        checkReleaseBuilds = false
        abortOnError = false
    }
}

dependencies {
    implementation("com.squareup.okhttp3:okhttp:4.12.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("com.github.nuitsjp.muse-gadget-android:media-rtc:$museGadgetSdkVersion")
    implementation("com.github.nuitsjp.muse-gadget-android:wakeword:$museGadgetSdkVersion")

    testImplementation("com.squareup.okhttp3:mockwebserver:4.12.0")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.16.1")
    testImplementation("org.json:json:20240303")
}
