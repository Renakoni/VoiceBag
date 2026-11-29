plugins {
    id("com.android.library")
}

android {
    namespace = "dev.renakoni.voicebox.model.voxcpm15"
    compileSdk = 37
    defaultConfig { minSdk = 31 }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
}

dependencies {
    implementation(project(":core"))
}
