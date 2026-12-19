import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.ksp)
}

// ── 版本号：唯一真相源在根目录 version.properties ──────────────────────────
//
// 段位规则由这里守住：minor / patch 一旦超过 10 就直接让构建失败，
// 而不是悄悄发一个 1.11.11-alpha1 出去。
// 合法：11.10.10-alpha11；非法：1.11.11-alpha1
// 2.6.0：预发布原来只有 alpha 一档，进候选期后要发 rc，另有 beta 档备用。
// 三档都要能被 versionCode 单调排序，见下面 versionCode 的分段。
val versionRegex = Regex("""^(\d+)\.(\d+)\.(\d+)(?:-(alpha|beta|rc)(\d+))?$""")
val versionText = Properties().apply {
    rootProject.file("version.properties").inputStream().use { load(it) }
}.getProperty("version")?.trim()
    ?: error("version.properties 里缺少 version")

val versionMatch = versionRegex.matchEntire(versionText)
    ?: error("版本号格式错误：$versionText，应为 <major>.<minor>.<patch>[-alpha<N>]")

val vMajor = versionMatch.groupValues[1].toInt()
val vMinor = versionMatch.groupValues[2].toInt()
val vPatch = versionMatch.groupValues[3].toInt()
val vStage = versionMatch.groupValues[4].takeIf { it.isNotEmpty() }
val vNum = versionMatch.groupValues[5].takeIf { it.isNotEmpty() }?.toInt()

check(vMajor in 1..21) { "major 必须在 1..21（versionCode 是 32 位整数，再大会溢出）：$versionText" }
check(vMinor in 0..10) { "minor 不能超过 10（不能出现 11），请进位到 major：$versionText" }
check(vPatch in 0..10) { "patch 不能超过 10（不能出现 11），请进位到 minor：$versionText" }
check(vStage != "alpha" || (vNum != null && vNum in 1..2999)) { "alpha 编号必须在 1..2999：$versionText" }
check(vStage != "beta" || (vNum != null && vNum in 1..2999)) { "beta 编号必须在 1..2999：$versionText" }
check(vStage != "rc" || (vNum != null && vNum in 1..2999)) { "rc 编号必须在 1..2999：$versionText" }

val appVersionName = versionText

// versionCode 分段：major(1e8) | minor(1e6) | patch(1e4) | tail，tail 见下。
//   alpha<N> → 1..2999 · beta<N> → 3001..5999 · rc<N> → 6001..8999 · 正式版 → 9000
// 这样 alpha1 < beta1 < rc1 < 正式版，升级不会出现「装了后一档装不回前一档」的倒挂。
val vTail = when (vStage) {
    "alpha" -> vNum!!.toLong()
    "beta" -> 3000L + vNum!!
    "rc" -> 6000L + vNum!!
    else -> 9000L
}
val appVersionCode = (
    vMajor.toLong() * 100_000_000L +
        vMinor.toLong() * 1_000_000L +
        vPatch.toLong() * 10_000L +
        vTail
    )
    .also { check(it in 1L..Int.MAX_VALUE.toLong()) { "versionCode 溢出：$it" } }
    .toInt()

android {
    namespace = "com.gazereel.vr"
    compileSdk = 35

    // alpha 阶段的固定签名。CI 与本地必须用同一把：否则每次构建签名不同，
    // 覆盖安装会失败，用户只能卸载重装——片源配置、断点、格式记忆全丢。
    // 正式发布前换成真正的 release keystore，并把口令移出仓库。
    val alphaKeystore = rootProject.file("keystore/gazereel-alpha.jks")
    signingConfigs {
        if (alphaKeystore.exists()) {
            getByName("debug") {
                storeFile = alphaKeystore
                storePassword = "gazereel-alpha"
                keyAlias = "gazereel"
                keyPassword = "gazereel-alpha"
            }
        }
    }

    defaultConfig {
        applicationId = "com.gazereel.vr"
        // PRD 3.5：Android 8.0+。minSdk 26 同时保证 Media3 与 Room 的最低要求。
        minSdk = 26
        targetSdk = 35
        versionCode = appVersionCode
        versionName = appVersionName
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // 2026-12-10：这一行曾经缺着，`assembleRelease` 打出来的包**没有任何签名块**
            // （apksigner 报 Missing META-INF/MANIFEST.MF），装到机器上就是「无法安装」。
            // alpha 阶段 release 与 debug 必须同一把钥匙，才能覆盖安装。
            if (alphaKeystore.exists()) {
                signingConfig = signingConfigs.getByName("debug")
            }
        }
    }

    compileOptions {
        // E6：jsoup 官方 README 要求开 core library desugaring（NIO 规格），
        // 否则在低版本 Android 上解析 HTTP 目录页会因 java.nio 缺失而崩。
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions { jvmTarget = "17" }

    buildFeatures { viewBinding = true }

    // PRD 5.3 / 风险登记册：Cardboard SDK 已归档，只以本地 AAR 形式提供（native C API + Java 辅助类）。
    // 未放入 AAR 时，工程使用 SensorHeadsetProvider（纯 Android 传感器）仍可编译运行；
    // 放入 app/libs/cardboard-sdk.aar 后自动加入 SDK 适配层源码，二者实现同一个 VrHeadsetProvider 接口。
    val cardboardAar = file("libs/cardboard-sdk.aar")
    if (cardboardAar.exists()) {
        sourceSets.getByName("main").java.srcDir("src/cardboard/java")
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE",
            "META-INF/LICENSE.txt",
            "META-INF/NOTICE",
            "META-INF/NOTICE.txt"
        )
    }
}

// ── 产物文件名：带上项目名与版本号 ──────────────────────────────────────
//
// 原来叫 app-debug.apk。装到手机上、或者在手机的「下载」目录里堆几个之后，
// 完全分不清哪个是哪个版本——出问题时也没法让用户报「你装的是哪一版」。
//
// 现在直接产出 GazeReel-1.0.0-alpha2.apk（非 debug 构建再加 -release 之类的后缀）。
androidComponents {
    onVariants { variant ->
        variant.outputs.forEach { output ->
            val impl = output as? com.android.build.api.variant.impl.VariantOutputImpl
                ?: return@forEach
            val suffix = if (variant.name == "debug") "" else "-${variant.name}"
            impl.outputFileName.set("GazeReel-$appVersionName$suffix.apk")
        }
    }
}

dependencies {
    // 本地 AAR / JAR：Cardboard SDK 放这里即可（不存在时 fileTree 为空，不影响构建）。
    implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.aar", "*.jar"))))

    // alpha41：本地 AAR 不会传递它自己的 Gradle 依赖，必须按官方
    // sdk/build.gradle 的 dependencies 逐条补齐。appcompat(1.7.0) 与 material(1.12.0)
    // 工程已有，下面三条是缺的。
    // 缺 protobuf-javalite 时，LensDistortion 构造会在 native 层回调
    // DeviceParamsUtils.parseCardboardDeviceParams → NoClassDefFoundError 挂起 →
    // native 继续 NewGlobalRef → ART CheckJNI abort(SIGABRT)。Java try-catch 接不住，
    // 这正是 alpha40「点进 VR 整个 APP 闪退、日志里没有记录」的根因。
    // 坐标与官方 v1.36.0 完全一致，不要自行升版本。
    implementation("com.google.android.gms:play-services-vision:20.1.3")
    implementation("com.google.protobuf:protobuf-javalite:3.19.4")
    implementation("org.jspecify:jspecify:1.0.0")

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.google.material)
    implementation(libs.lifecycle.runtime.ktx)
    implementation(libs.kotlinx.coroutines.android)

    // 解码与缓冲（PRD 5.3 / 6.1）
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.datasource)
    implementation(libs.media3.common)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // SMB2/SMB3 随机读（PRD 6.3）。0.13.0 提供 File.read(buffer, fileOffset, ...) 与 File.getLength()。
    implementation(libs.smbj)

    // E6 / 检查表：HTTP 目录页解析。jsoup 自身零传递依赖；
    // coreLibraryDesugaring 用 NIO 规格（jsoup 官方对 Android 的明确要求）。
    implementation(libs.jsoup)
    coreLibraryDesugaring(libs.desugar.jdk.libs.nio)

    // 共享枚举 + 设备名的默认路径（SmbShareLister）：srvsvc 的 NetrShareEnum 与
    // NetrServerGetInfo 都走它的 dcerpc/msrpc 实现，手写 DCE/RPC 已整段删除。
    // 播放与目录遍历仍走 smbj，两者各管一段，不互相替代。
    // 不排除 bcprov：jcifs 的 NtlmPasswordAuthenticator 算 NTLM 哈希时直接引用
    // org/bouncycastle（已用 javap 核实），排除会在认证时 NoClassDefFoundError。
    // Android 系统内置的是 com.android.org.bouncycastle，包名不同，不会冲突。
    // 代价是 APK 变大。
    implementation(libs.jcifs.ng) {
        // provided 作用域不会传递，这里显式挡掉 servlet 相关类，避免误打包。
        exclude(group = "javax.servlet", module = "javax.servlet-api")
    }

    // 片库索引、观看进度、格式覆盖表（PRD 7）
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    testImplementation(libs.junit)
}

// CI / 发版脚本读版本号用：./gradlew -q :app:printVersion
tasks.register("printVersion") {
    doLast {
        println(appVersionName)
    }
}
