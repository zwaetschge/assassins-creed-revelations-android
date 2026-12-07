plugins { id("com.android.application") }

android {
    namespace = "ch.plum.acrrecomp"
    compileSdk = 35
    ndkVersion = "27.3.13750724"   // the NDK tools/build_android_so.sh uses; AGP strips libacrrecomp.so with it
    buildToolsVersion = "35.0.0"
    defaultConfig {
        applicationId = "ch.plum.acrrecomp"
        minSdk = 29
        targetSdk = 35
        versionCode = 5
        versionName = "0.1.4"
        ndk { abiFilters += "arm64-v8a" }
    }
    // libacrrecomp.so (runtime + lifted game code) is prebuilt locally with the
    // NDK from the user's own ACRSP.exe; see port/RECOMP_STATUS.md.
    packaging {
        jniLibs {
            useLegacyPackaging = true
            keepDebugSymbols += "**/libvulkan_turnip.so"
        }
    }
    androidResources {
        noCompress += "bin"
    }
    buildTypes {
        getByName("debug") { isDebuggable = true }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
