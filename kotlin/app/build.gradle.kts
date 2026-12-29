import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    kotlin("multiplatform") version "2.2.20"
    kotlin("plugin.compose") version "2.2.20"
    kotlin("plugin.serialization") version "2.2.20"
    id("org.jetbrains.compose") version "1.9.3"
    id("com.android.application") version "8.13.1"
    id("com.chaquo.python") version "17.2.0"
}

val repository = rootProject.layout.projectDirectory.dir("..")
val pythonSources = layout.buildDirectory.dir("pythonSources")
val desktopResources = layout.buildDirectory.dir("desktopResources")
val generatedIconResources = layout.buildDirectory.dir("diaryAndroidResources")
val bundledDropboxAssets = layout.buildDirectory.dir("diaryPrivateAssets")
val bundledDropboxConfig = providers.gradleProperty("diaryDropboxConfig").orNull?.let { file(it) }
val diarySecret = repository.file("secret.py")
val checkDiarySecret by tasks.registering {
    doLast {
        require(diarySecret.asFile.isFile && diarySecret.asFile.length() > 0) {
            "Для сборки нужен непустой secret.py в корне проекта."
        }
    }
}
val configuredPython = providers.gradleProperty("diaryPython").filter { it.isNotBlank() }
val pythonExecutable = configuredPython.orElse("python")
val desktopMainClass = "ru.diary.compose.DesktopMainKt"
val diaryVersion = providers.fileContents(repository.file("Backend/version.py")).asText.map {
    Regex("APP_VERSION\\s*=\\s*\"([^\"]+)\"").find(it)!!.groupValues[1]
}

kotlin {
    jvmToolchain(17)
    compilerOptions.optIn.add("kotlin.time.ExperimentalTime")
    androidTarget { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    jvm("desktop") { compilerOptions.jvmTarget.set(JvmTarget.JVM_17) }
    sourceSets {
        commonMain.dependencies {
            implementation(compose.foundation)
            implementation(compose.components.resources)
            implementation("org.jetbrains.compose.material3:material3:1.9.0")
            implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.2")
            implementation("org.jetbrains.kotlinx:kotlinx-serialization-json:1.9.0")
            implementation("org.jetbrains.kotlinx:kotlinx-datetime:0.7.1")
        }
        commonTest.dependencies { implementation(kotlin("test")) }
        androidMain.dependencies {
            implementation("androidx.activity:activity-compose:1.10.1")
            implementation("androidx.core:core-ktx:1.17.0")
        }
        val desktopMain by getting {
            dependencies {
                implementation(compose.desktop.currentOs)
                implementation("net.java.dev.jna:jna-platform:5.14.0")
                implementation("org.jetbrains.kotlinx:kotlinx-coroutines-swing:1.10.2")
            }
        }
    }
}

tasks.named<ProcessResources>("desktopProcessResources") {
    from(repository.file("assets/dnevnik.ico"))
}

val signingVariables = listOf("DIARY_KEYSTORE", "DIARY_STORE_PASSWORD", "DIARY_KEY_ALIAS", "DIARY_KEY_PASSWORD")
val releaseSigning = signingVariables.associateWith { providers.environmentVariable(it).orNull }
check(releaseSigning.values.all { it.isNullOrBlank() } || releaseSigning.values.none { it.isNullOrBlank() }) {
    "Укажите все четыре переменные подписи APK: ${signingVariables.joinToString()}."
}

android {
    namespace = "ru.diary.compose"
    compileSdk = 36
    defaultConfig {
        applicationId = if (bundledDropboxConfig == null) "ru.diary.compose" else "ru.diary.compose.dropbox"
        manifestPlaceholders["diaryAppLabel"] = if (bundledDropboxConfig == null) "Дневник" else "Дневник Dropbox"
        minSdk = 26
        targetSdk = 36
        versionCode = providers.gradleProperty("diaryVersionCode").orElse("3").get().toInt()
        versionName = diaryVersion.get()
    }
    sourceSets.getByName("main") {
        manifest.srcFile("src/androidMain/AndroidManifest.xml")
        res.srcDirs("src/androidMain/res", generatedIconResources)
        assets.srcDir(bundledDropboxAssets)
    }
    flavorDimensions += "abi"
    productFlavors {
        create("universal") {
            dimension = "abi"
            ndk.abiFilters += listOf("arm64-v8a", "x86_64")
        }
        create("arm64") {
            dimension = "abi"
            ndk.abiFilters += "arm64-v8a"
        }
    }
    if (releaseSigning.values.none { it.isNullOrBlank() }) {
        val releaseKey = signingConfigs.create("diaryRelease") {
            storeFile = file(releaseSigning.getValue("DIARY_KEYSTORE")!!)
            storePassword = releaseSigning.getValue("DIARY_STORE_PASSWORD")
            keyAlias = releaseSigning.getValue("DIARY_KEY_ALIAS")
            keyPassword = releaseSigning.getValue("DIARY_KEY_PASSWORD")
        }
        buildTypes.getByName("release").signingConfig = releaseKey
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

val stageAndroidPython by tasks.registering(Sync::class) {
    from(repository) { include("diary_bridge.py", "Backend/**/*.py") }
    into(pythonSources)
}

val stageAndroidIcon by tasks.registering(Sync::class) {
    from(repository.file("assets/dnevnik.png")) {
        into("drawable-nodpi")
        rename { "diary_icon.png" }
    }
    into(generatedIconResources)
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(stageAndroidIcon) }
if (bundledDropboxConfig != null) {
    require(bundledDropboxConfig.isFile) { "Укажите существующий файл в -PdiaryDropboxConfig." }
}
val stageDropboxConfig by tasks.registering(Sync::class) {
    if (bundledDropboxConfig != null) {
        from(bundledDropboxConfig) { rename { "diary-config.json" } }
    }
    dependsOn(checkDiarySecret)
    from(diarySecret)
    into(bundledDropboxAssets)
}
tasks.matching { it.name == "preBuild" }.configureEach { dependsOn(stageDropboxConfig) }
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("PythonSources") }.configureEach {
    dependsOn(stageAndroidPython)
}

chaquopy {
    defaultConfig {
        version = "3.13"
        buildPython(pythonExecutable.get())
        pip {
            install("dropbox==12.0.2")
            install("cryptography==42.0.8")
            install("Pillow==11.0.0")
            install("requests==2.32.5")
            install("tzdata==2025.3")
        }
    }
    sourceSets.getByName("main").srcDir(pythonSources.get().asFile)
}

val appAssets = layout.buildDirectory.dir("diaryComposeResources")
val stageAssets by tasks.registering(Sync::class) {
    from(layout.projectDirectory.dir("src/commonMain/composeResources"))
    from(repository.dir("assets")) {
        include("fonts/*LICENSE.txt", "licenses/dayplanner-LICENSE.txt", "old/*/*.png",
            "minimalistic/*/*.png", "minimalistic-blue/*/*.png", "dnevnik.png")
        into("files")
    }
    from(repository.dir("assets/fonts")) {
        include("*.ttf")
        into("font")
    }
    into(appAssets)
}
compose.resources.customDirectory("commonMain", stageAssets.map { appAssets.get() })

val bundleDesktopBackend by tasks.registering(Exec::class) {
    val output = desktopResources.map { it.dir("windows/backend") }
    inputs.files(fileTree(repository) { include("diary_bridge.py", "Backend/**/*.py", "kotlin/requirements-desktop.txt") })
    inputs.property("python", pythonExecutable)
    outputs.dir(output)
    workingDir(repository.asFile)
    doFirst {
        commandLine(
            pythonExecutable.get(), "-m", "PyInstaller", "--noconfirm", "--onedir", "--console",
            "--exclude-module", "secret", "--exclude-module", "flet",
            "--name", "DiaryBackend", "--distpath", output.get().asFile,
            "--workpath", layout.buildDirectory.dir("pyinstaller/work").get().asFile,
            "--specpath", layout.buildDirectory.dir("pyinstaller").get().asFile,
            repository.file("diary_bridge.py").asFile,
        )
    }
}

val stageDesktopSecret by tasks.registering(Sync::class) {
    dependsOn(checkDiarySecret)
    from(diarySecret)
    into(desktopResources.map { it.dir("windows/defaults") })
}

compose.desktop {
    application {
        from(kotlin.targets["desktop"])
        mainClass = desktopMainClass
        nativeDistributions {
            packageName = "Diary"
            packageVersion = diaryVersion.get()
            appResourcesRootDir.set(desktopResources)
            modules("java.desktop")
            windows { iconFile.set(repository.file("assets/dnevnik.ico")) }
        }
    }
}

tasks.matching { it.name in setOf("prepareAppResources", "prepareReleaseAppResources") }.configureEach {
    dependsOn(bundleDesktopBackend, stageDesktopSecret)
}
tasks.matching { it.name in setOf("createDistributable", "createReleaseDistributable") }.configureEach {
    inputs.files(stageDesktopSecret).withPropertyName("bundledDesktopSecret")
}
val desktopCompilation = kotlin.targets["desktop"].compilations["main"]
val desktopRuntime = configurations.named("desktopRuntimeClasspath")

tasks.register<JavaExec>("runFromSource") {
    group = "application"
    description = "Run the Compose window with the Python backend from the checkout."
    dependsOn("desktopMainClasses")
    classpath(desktopCompilation.output.allOutputs, desktopRuntime)
    mainClass.set(desktopMainClass)
}

tasks.withType<JavaExec>().matching { it.name == "run" || it.name == "runFromSource" }.configureEach {
    val localPython = repository.file(".venv-kotlin/Scripts/python.exe").asFile
    workingDir(repository.asFile)
    environment("DIARY_SOURCE_DIR", repository.asFile.absolutePath)
    environment("DIARY_PYTHON", configuredPython.orNull ?: localPython.takeIf { it.isFile }?.absolutePath ?: "python")
}

val installer = layout.projectDirectory.file("installer/Diary.iss")
val appImage = layout.buildDirectory.dir("compose/binaries/main/app/Diary")
val installerOutput = layout.buildDirectory.dir("compose/binaries/main/exe")
val innoCompiler = providers.gradleProperty("innoSetupCompiler")
    .orElse(providers.environmentVariable("INNO_SETUP_COMPILER")).orElse("ISCC.exe")

val engineOutput = layout.buildDirectory.dir("installer/engine")
val setupName = diaryVersion.map { "Diary-Compose-$it-x64-Setup.exe" }
val engine = engineOutput.zip(setupName) { dir, name -> dir.file(name) }
val buildInstallerEngine by tasks.registering(Exec::class) {
    dependsOn("createDistributable")
    inputs.file(installer)
    inputs.file(repository.file("assets/dnevnik.ico"))
    inputs.dir(appImage)
    inputs.property("version", diaryVersion)
    inputs.property("innoCompiler", innoCompiler)
    outputs.file(engine)
    doFirst {
        val image = appImage.get().asFile
        val longestRelativePath = image.walkTopDown().filter { it.isFile }.maxOf { it.relativeTo(image).path.length }
        commandLine(
            innoCompiler.get(), "/DAppImage=${image.absolutePath}", "/DDiaryImagePathLength=$longestRelativePath",
            "/DDiaryVersion=${diaryVersion.get()}",
            "/DOutputPath=${engineOutput.get().asFile.absolutePath}",
            installer.asFile.absolutePath,
        )
    }
}

tasks.register<Exec>("packageWindowsInstaller") {
    group = "distribution"
    description = "Bundle the WPF installer and the Inno Setup engine in one Windows executable."
    dependsOn(buildInstallerEngine)
    val ui = layout.projectDirectory.dir("installer")
    val output = installerOutput.zip(setupName) { dir, name -> dir.file(name) }
    inputs.files(ui.asFileTree.matching { include("*.cs", "*.xaml", "*.manifest") })
    inputs.file(repository.file("assets/dnevnik.ico"))
    inputs.file(engine)
    outputs.file(output)
    workingDir(ui)
    doFirst {
        val framework = File(System.getenv("SystemRoot"), "Microsoft.NET/Framework64/v4.0.30319")
        val exe = output.get().asFile
        exe.parentFile.mkdirs()
        val version = layout.buildDirectory.file("installer/Version.cs").get().asFile
        version.writeText("[assembly: System.Reflection.AssemblyVersion(\"${diaryVersion.get()}\")]")
        commandLine(
            framework.resolve("csc.exe"), "/nologo", "/target:winexe", "/platform:x64", "/optimize+",
            "/codepage:65001", "/win32manifest:setup.manifest", "/out:${exe.absolutePath}",
            "/win32icon:${repository.file("assets/dnevnik.ico").asFile.absolutePath}",
            "/lib:${framework.resolve("WPF")}", "/r:WindowsBase.dll,PresentationCore.dll,PresentationFramework.dll,System.Xaml.dll",
            "/resource:${engine.get().asFile.absolutePath},Engine.exe",
            "/resource:Wizard.xaml",
            version, "Wizard.cs", "FolderPicker.cs", "Installation.cs",
        )
    }
}
