plugins {
    id("com.android.application")
}

android {
    namespace = "com.aliya.hyfilemgr"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.aliya.hyfilemgr"
        minSdk = 23   // media3 1.11.1 要求
        targetSdk = 34   // 保持 34：升 36 会强制 edge-to-edge、onBackPressed 失效等
        // 版本号唯一来源：本文件
        versionCode = 17
        versionName = "1.0.11"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        // 开启核心库脱糖（desugaring）
        //
        // 为什么：本项目 minSdk = 23，但代码里用了多处 API 24/33 才有的
        // Java 库接口：
        //   • java.util.function.Supplier / Consumer（API 24）
        //     —— FileOps.runAsync、模块内的对话框回调
        //   • ConcurrentHashMap.computeIfAbsent（API 24）—— ZipCache
        //   • List.removeIf（API 24）—— ZipCache
        //   • String.repeat（API 33）—— 编辑器回车自动缩进
        // 不开脱糖时，Android 6.x/7.x 上这些调用会
        // NoClassDefFoundError / NoSuchMethodError 崩溃。
        // （lint.abortOnError=false 把 NewApi 检查掩盖了，所以一直没暴露。）
        isCoreLibraryDesugaringEnabled = true
    }

    // ── ABI 分包：每个 ABI 一个 APK + 保留全量包 ──
    //
    // 为什么：release APK 里有 4 份 libzstd-jni.so（dex 38% + libzstd 34% +
    // resources.arsc 15%）。绝大多数设备只需要自己那一个 ABI。实测 1.0.10：
    // universal 7,070,131 B，arm64-v8a 5,110,948 B（少 1.96 MB，≈ 28%）。
    // 保留 universal（全量）两重作用：
    //   1. 不在列表里的 ABI（如 x86 模拟器、旧 32 位设备）仍能安装；
    //   2. 更新清单的 apkUrl 仍指向全量包，旧客户端（不认 apks 字段）还能正常升级。
    splits {
        abi {
            isEnable = true
            reset()
            include("armeabi-v7a", "arm64-v8a", "x86", "x86_64")
            isUniversalApk = true
        }
    }

    // ── 签名配置：复用 HY_VQ 的发布密钥 ──
    // 密钥不在仓库内，从工作区 etc/keys 读取；缺失则回退 debug 签名（不影响本地编译）。
    signingConfigs {
        create("release") {
            val ksDir = System.getenv("HY_KEYS_DIR") ?: "/root/keys"
            val ks = file("$ksDir/hyvq-release.jks")
            val passFile = file("$ksDir/.storepass")
            if (ks.exists() && passFile.exists()) {
                storeFile = ks
                storePassword = passFile.readText().trim()
                keyAlias = "hyvq"
                keyPassword = passFile.readText().trim()
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true   // 未引用资源也一并裁掉（此前只缩了代码）
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.getByName("release")
        }
        debug {
            // debug 也用发布密钥：避免 DSH 更新重建 debug.keystore 后
            // 每次安装都报 INSTALL_FAILED_UPDATE_INCOMPATIBLE
            signingConfig = signingConfigs.getByName("release")
        }
    }

    lint {
        // 2026-11-22：Error 已清零（原 21 个，含 9 处会导致 API 23/24 崩溃的
        // NewApi），因此可以打开 abortOnError 防回归。
        // 新增的 Error 会立即阻断构建，而不是像以前那样被静默忽略。
        checkReleaseBuilds = true
        abortOnError = true

        // ── 已确认为噪音的规则，逐条关闭并说明原因 ──
        //
        // UnsafeOptInUsageError：media3 把部分 API 标为 @UnstableApi
        //（表示小版本升级时可能改名，并非不可用）。整个播放器本来就在用
        // 这些 API，逐个加 @OptIn 没有意义。运行期无影响。
        disable += "UnsafeOptInUsageError"

        // SetTextI18n / HardcodedText：本项目只做中文，不做 i18n。
        // 每次跑 lint 都刷 130 条噪音，淹没真正的问题。
        disable += "SetTextI18n"
        disable += "HardcodedText"
    }
}

dependencies {
    // 核心库脱糖：提供 API 24/33 的 Java 库接口在 minSdk 23 上的实现
    // （Supplier / Consumer / computeIfAbsent / removeIf / String.repeat 等）
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

    // 单元测试（JVM 上跑，不需要设备）：只覆盖 util/ 下的纯函数。
    // 项目此前无任何测试；这几块纯函数（文件名/格式化/扩展名判断）是
    // 唯一能低门槛单测的部分——其余方法都直接依赖 Context。
    testImplementation("junit:junit:4.13.2")
    // 单测里要用真实的 org.json：android.jar 里的只是会抛「not mocked」的桩，
    // 而版本清单的解析与择优逻辑（UpdateFeed.parse）值得在 JVM 上直接测。
    // 仅测试期生效，不进 APK。
    testImplementation("org.json:json:20240303")

    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.6.1")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity:1.9.3")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    // 图片查看器分页滑动（跟手拖动 + 相邻图可见，与主流相册一致）
    implementation("androidx.viewpager2:viewpager2:1.1.0")
    // 图片查看器深缩放：分块加载，超大图可放大到 1:1 而不 OOM。
    // 采用 androidx 变体（对应 AOSP 收入的 3.10.0 版本）。
    implementation("com.davemorrissey.labs:subsampling-scale-image-view-androidx:3.10.0")
    // GIF 动画（含 NDK 解码，低版本系统也能播）
    implementation("pl.droidsonroids.gif:android-gif-drawable:1.2.29")
    // EXIF 读取（结合方向、信息层）
    implementation("androidx.exifinterface:exifinterface:1.3.7")
    // 文件列表下拉刷新
    implementation("androidx.swiperefreshlayout:swiperefreshlayout:1.1.0")

    // 文件管理内置播放器（从 HY_VQ 剥离）
    implementation("androidx.media3:media3-exoplayer:1.11.1")
    implementation("androidx.media3:media3-ui:1.11.1")
    // HLS（m3u8）：解析播放列表 + 拉取 ts 分片。
    // 没有这个模块，播放器遇到 .m3u8 只会报「无法播放该格式」。
    implementation("androidx.media3:media3-exoplayer-hls:1.11.1")
    // DASH（.mpd）——PlayerCore 早就给 .mpd 设了 APPLICATION_MPD mimeType，
    // 但一直缺这个模块，导致 ExoPlayer 找不到 DashMediaSource.Factory，
    // 表现为「播放列表格式无法解析」（README 已知限制里记过）。
    implementation("androidx.media3:media3-exoplayer-dash:1.11.1")

    // 播放器网络数据源（PlayerCore 需要）
    implementation("androidx.media3:media3-datasource-okhttp:1.11.1")
    implementation("com.squareup.okhttp3:okhttp:4.11.0")

    // ZIP 加密解出（从 HY_VQ 剥离）
    implementation("net.lingala.zip4j:zip4j:2.11.6")
    // TAR / TAR.GZ / GZ 真实支持（zip4j 只覆盖 ZIPC/7Z）
    implementation("org.apache.commons:commons-compress:1.26.0")
    // commons-compress 在 POM 里把 codec/io/lang3 标为 optional，不会自动传递。
    // TarArchiveOutputStream 的构造函数实际用到 org.apache.commons.codec.Charsets，
    // 缺了它会在运行时抛 NoClassDefFoundError（实测：所有 tar 家族压缩全部失败）。
    implementation("commons-codec:commons-codec:1.17.1")
    // commons-compress 1.20 把 xz / zstd 设为 optional，不会传递引入。
    // 缺这两个会在 tar.xz / tar.zst 分支抛 NoClassDefFoundError。
    implementation("org.tukaani:xz:1.10")
    implementation("com.github.luben:zstd-jni:1.5.5-11@aar")
    // RAR 解压（RAR 压缩格式专有，无开源压缩实现）
    implementation("com.github.junrar:junrar:8.1.2")
}
