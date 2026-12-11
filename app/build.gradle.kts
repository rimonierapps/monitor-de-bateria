plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
 namespace = "br.com.rimonier.monitorbateria"
 compileSdk = 35
 defaultConfig { applicationId = "br.com.rimonier.monitorbateria"; minSdk = 26; targetSdk = 35; versionCode = 2; versionName = "1.1" }
 compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
 kotlinOptions { jvmTarget = "17" }
}
