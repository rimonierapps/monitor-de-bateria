plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
 namespace = "br.com.rimonier.monitorbateria"
 compileSdk = 35
 defaultConfig { applicationId = "br.com.rimonier.monitorbateria"; minSdk = 26; targetSdk = 35; versionCode = 4; versionName = "3.0" }
 signingConfigs { getByName("debug") { storeFile = file("debug.keystore"); storePassword = "android"; keyAlias = "androiddebugkey"; keyPassword = "android" } }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
}
