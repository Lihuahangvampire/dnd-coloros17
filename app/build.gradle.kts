plugins {
    alias(libs.plugins.android.application)
}

android {
    namespace = "com.dnd.coloros17"

    defaultConfig {
        applicationId = "com.dnd.coloros17"
        versionCode = 170228
        versionName = "17.2.28"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    packaging {
        resources {
            merges += "META-INF/xposed/*"
        }
    }

    androidResources {
        noCompress += listOf("xposed_init")
    }
}

dependencies {
    compileOnly(libs.libxposed.api)

    implementation(project(":iris-ui"))
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
}









