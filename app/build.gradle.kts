plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    namespace = "com.bolas.noar"
    compileSdk = 34
    defaultConfig { applicationId = "com.bolas.noar"; minSdk = 24; targetSdk = 34; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
}
dependencies {
    implementation("com.google.ar:core:1.44.0")
    implementation("com.google.mediapipe:tasks-vision:0.10.14")
}
// baixa o modelo da mão na primeira compilação
val modelo = tasks.register("baixarModelo") {
    doLast {
        val f = file("src/main/assets/hand_landmarker.task")
        if (!f.exists()) {
            f.parentFile.mkdirs()
            val url = "https://storage.googleapis.com/mediapipe-models/hand_landmarker/hand_landmarker/float16/1/hand_landmarker.task"
            val tmp = File(f.path + ".tmp")
            uri(url).toURL().openStream().use { i -> tmp.outputStream().use { i.copyTo(it) } }
            tmp.renameTo(f)
        }
    }
}
tasks.named("preBuild") { dependsOn(modelo) }
