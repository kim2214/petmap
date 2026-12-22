import java.util.Properties

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.hilt)
    alias(libs.plugins.androidx.baselineprofile)
}

// local.properties 에서 비공개 키를 읽어 BuildConfig / Manifest 로 주입한다.
val localProps = Properties().apply {
    val f = rootProject.file("local.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
fun prop(key: String, default: String = "") = localProps.getProperty(key) ?: default

// 릴리스 서명 설정(keystore.properties). 없으면 디버그 서명으로 폴백한다(로컬 검증용).
val keystoreProps = Properties().apply {
    val f = rootProject.file("keystore.properties")
    if (f.exists()) f.inputStream().use { load(it) }
}
// storeFile 키 존재만으로 판단하면 오타/부분 설정 시 빌드 후반에 모호한 에러가 난다.
// 파일 실존 + 4개 프로퍼티 전부를 확인하고, 부분 설정은 즉시 명시적으로 실패시킨다.
val hasReleaseKeystore = keystoreProps.getProperty("storeFile").let { storeFile ->
    when {
        storeFile == null -> false
        !rootProject.file(storeFile).exists() ->
            error("keystore.properties 의 storeFile 이 존재하지 않습니다: $storeFile")
        listOf("storePassword", "keyAlias", "keyPassword").any { keystoreProps.getProperty(it) == null } ->
            error("keystore.properties 에 storePassword/keyAlias/keyPassword 중 누락이 있습니다.")
        else -> true
    }
}

android {
    namespace = "com.kimdev.petmap"
    // 37: lifecycle 2.11·hilt-navigation-compose 1.4 등이 요구.
    compileSdk = 37

    defaultConfig {
        applicationId = "com.kimdev.petmap"
        minSdk = 24
        targetSdk = 37
        versionCode = 15
        versionName = "1.12"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"

        // 네이버 지도 Client ID (NCP key id) — local.properties 의 naver.map.clientId 값
        manifestPlaceholders["naverMapClientId"] = prop("naver.map.clientId", "PLACEHOLDER")

        // AdMob: 디버그 빌드는 Google 공식 테스트 ID 사용(아래 release 에서 실제 ID 로 덮어씀).
        // ID 는 APK 에 포함되어 비밀이 아니므로 하드코딩한다.
        manifestPlaceholders["admobAppId"] = "ca-app-pub-3940256099942544~3347511713"
        // Firebase 수집은 스토어 빌드(release)에서만 켠다. 디버그 실행·계측 테스트·프로필 생성 빌드의 크래시와
        // 이벤트가 운영 통계에 섞이지 않게 기본은 끔.
        manifestPlaceholders["crashlyticsCollection"] = "false"
        manifestPlaceholders["analyticsDeactivated"] = "true"
        buildConfigField(
            "String", "ADMOB_BANNER_UNIT_ID",
            "\"ca-app-pub-3940256099942544/6300978111\"",
        )
    }

    signingConfigs {
        if (hasReleaseKeystore) {
            create("release") {
                storeFile = rootProject.file(keystoreProps.getProperty("storeFile"))
                storePassword = keystoreProps.getProperty("storePassword")
                keyAlias = keystoreProps.getProperty("keyAlias")
                keyPassword = keystoreProps.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            // 릴리스 빌드만 실제 AdMob ID 사용
            manifestPlaceholders["admobAppId"] = "ca-app-pub-1641853512361199~7767904833"
            manifestPlaceholders["crashlyticsCollection"] = "true"
            manifestPlaceholders["analyticsDeactivated"] = "false"
            buildConfigField(
                "String", "ADMOB_BANNER_UNIT_ID",
                "\"ca-app-pub-1641853512361199/6256079867\"",
            )
            // 실제 keystore 가 있으면 릴리스 서명, 없으면 로컬 검증용으로 디버그 서명.
            // 디버그 서명 산출물도 파일명은 app-release.* 라 배포 사고 여지가 있으므로 경고를 남기고,
            // 스토어 업로드용 bundleRelease 는 아래 가드에서 아예 실패시킨다.
            signingConfig = if (hasReleaseKeystore) {
                signingConfigs.getByName("release")
            } else {
                logger.warn(
                    "경고: keystore.properties 없음 → release 빌드가 디버그 키로 서명됩니다(로컬 검증 전용, 배포 불가)."
                )
                signingConfigs.getByName("debug")
            }
        }
    }

    // ABI 별 APK 분리(네이티브 라이브러리 4종 → 기기별 1종)로 APK 용량 대폭 축소.
    // release 빌드에만 적용(debug 는 유니버설 app-debug.apk 유지해 개발 설치 편의).
    // 스토어 배포는 bundleRelease(.aab) 권장.
    splits {
        abi {
            // APK 빌드(assembleRelease)에서만 ABI 분리. bundleRelease(.aab)는 Play 가 분리하므로 끔.
            val isApkRelease = gradle.startParameter.taskNames.any {
                it.contains("assembleRelease", ignoreCase = true)
            }
            // -Ppetmap.abiSplit: 디버그도 ABI 별로 분리(저장 공간이 빠듯한 에뮬레이터에 x86_64 만 설치할 때)
            isEnable = isApkRelease || providers.gradleProperty("petmap.abiSplit").isPresent
            reset()
            include("arm64-v8a", "armeabi-v7a", "x86", "x86_64")
            isUniversalApk = false
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
        // minSdk 24 에서 java.time 등 Java 8+ API 사용을 위한 디슈가링
        isCoreLibraryDesugaringEnabled = true
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests {
            // android.util.Log 등 스텁 프레임워크 호출이 예외 대신 기본값을 반환하게 한다.
            // (없으면 로깅이 있는 코드 경로를 유닛 테스트로 덮을 수 없다)
            isReturnDefaultValues = true
        }
    }
}

// Baseline Profile 플러그인이 만드는 nonMinifiedRelease(프로필 생성용)·benchmarkRelease(매크로벤치마크용)는
// release 에서 initWith 해 실제 AdMob ID 와 Firebase 수집 설정을 물려받는다. 에뮬레이터에서 실제 광고를 요청하거나
// 운영 통계에 섞이지 않도록 테스트 ID·수집 끔으로 되돌린다.
androidComponents {
    for (buildType in listOf("nonMinifiedRelease", "benchmarkRelease")) {
        onVariants(selector().withBuildType(buildType)) { variant ->
            variant.manifestPlaceholders.put("admobAppId", "ca-app-pub-3940256099942544~3347511713")
            variant.manifestPlaceholders.put("crashlyticsCollection", "false")
            variant.manifestPlaceholders.put("analyticsDeactivated", "true")
            variant.buildConfigFields?.put(
                "ADMOB_BANNER_UNIT_ID",
                com.android.build.api.variant.BuildConfigField("String", "\"ca-app-pub-3940256099942544/6300978111\"", null),
            )
        }
    }
}

// 생성된 프로필(app/src/release/generated/baselineProfiles/)은 리포에 커밋한다.
// 재생성: 에뮬레이터/기기 연결 후 ./gradlew :app:generateBaselineProfile (README "Baseline Profile" 참고)
baselineProfile {
    // 빌드마다 자동 생성하지 않는다 — 기기가 필요하고 느리다. 명시적 태스크로만 갱신.
    automaticGenerationDuringBuild = false
    saveInSrc = true
}

kotlin {
    compilerOptions {
        jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        // 생성자 val 파라미터의 어노테이션(@StringRes 등)을 파라미터+프로퍼티 양쪽에 적용
        // (Kotlin 2.x 의 미래 기본값을 미리 채택 — KT-73255 경고 제거)
        freeCompilerArgs.add("-Xannotation-default-target=param-property")
    }
}

ksp {
    // Room 스키마 JSON 내보내기(exportSchema=true). 생성물은 리포에 커밋한다.
    arg("room.schemaLocation", "$projectDir/schemas")
}

// 스토어 업로드용 .aab 가 디버그 키로 만들어지는 사고 방지.
// 로컬 검증이 목적이면 -PallowDebugSigning 으로 명시적으로 우회할 수 있다.
// google-services.json 이 없으면 Firebase 가 통째로 빠진 채 조용히 빌드된다(1.5 때 Crashlytics 미수신 우려와
// 같은 종류) → 스토어 빌드에선 막고, 의도한 것이면 -PallowNoFirebase 로 우회한다.
tasks.matching { it.name == "bundleRelease" }.configureEach {
    // doFirst 람다는 configuration cache 에 직렬화된다 — 빌드스크립트 객체(project 등)를
    // 캡처하면 안 되므로 구성 시점에 Boolean 으로 평가해 값만 캡처한다.
    val keystoreReady = hasReleaseKeystore
    val allowDebugSigning = providers.gradleProperty("allowDebugSigning").isPresent
    val firebaseReady = file("google-services.json").exists()
    val allowNoFirebase = providers.gradleProperty("allowNoFirebase").isPresent
    // 네이버 지도 Client ID 가 없으면 자리표시 값으로 빌드돼, 크래시 없이 빈 격자 지도만 나오는 앱이 스토어에 올라간다
    // (401 은 logcat 에만 남는다). CI 처럼 키 없이 빌드 경로만 확인하려면 -PallowNoMapKey.
    val mapKeyReady = prop("naver.map.clientId").let { it.isNotBlank() && it != "PLACEHOLDER" }
    val allowNoMapKey = providers.gradleProperty("allowNoMapKey").isPresent
    doFirst {
        if (!keystoreReady && !allowDebugSigning) {
            throw GradleException(
                "bundleRelease 는 릴리스 키스토어가 필요합니다. keystore.properties 를 설정하거나 " +
                    "로컬 검증용이면 -PallowDebugSigning 을 지정하세요."
            )
        }
        if (!mapKeyReady && !allowNoMapKey) {
            throw GradleException(
                "bundleRelease 는 local.properties 의 naver.map.clientId 가 필요합니다(없으면 지도가 빈 격자로 나옴). " +
                    "키 없이 빌드 경로만 확인하려면 -PallowNoMapKey 를 지정하세요."
            )
        }
        if (!firebaseReady && !allowNoFirebase) {
            throw GradleException(
                "bundleRelease 는 app/google-services.json 이 필요합니다(없으면 Crashlytics/Analytics 가 빠진 채 " +
                    "빌드됨). Firebase 없이 만들 의도면 -PallowNoFirebase 를 지정하세요."
            )
        }
    }
}

dependencies {
    constraints {
        // espresso 3.7/test-core 1.7 이 concurrent-futures 1.2+ 를 요구하는데, consistent resolution 이
        // 앱 런타임에서 해석된 1.1 을 androidTest 에 강제해 충돌한다 → 앱 런타임을 1.3 으로 정렬.
        implementation("androidx.concurrent:concurrent-futures:1.3.0")
    }

    // Java 8+ API 디슈가링(java.time 등) — minSdk 24 지원
    coreLibraryDesugaring(libs.desugar.jdk.libs)

    // Baseline Profile: 동봉된 프로필을 설치 직후 ART 에 넘겨 콜드 스타트 JIT 비용을 줄인다
    implementation(libs.androidx.profileinstaller)
    baselineProfile(project(":baselineprofile"))

    // AndroidX core / lifecycle
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.play.services.ads)
    implementation(libs.user.messaging.platform) // 광고 동의(UMP)
    implementation(libs.play.review)             // 인앱 리뷰
    implementation(libs.play.app.update)         // 인앱 업데이트(유연)

    // Firebase (Crashlytics + Analytics). 실제 동작은 google-services.json 이 있어야 활성화됨.
    implementation(platform(libs.firebase.bom))
    implementation(libs.firebase.analytics)
    implementation(libs.firebase.crashlytics)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)

    // Compose
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.material.icons.extended)
    implementation(libs.androidx.navigation.compose)

    // Hilt (DI)
    implementation(libs.hilt.android)
    ksp(libs.hilt.compiler)
    implementation(libs.androidx.hilt.navigation.compose)

    // Room (local DB)
    implementation(libs.room.runtime)
    implementation(libs.room.ktx)
    ksp(libs.room.compiler)

    // 원격 데이터 갱신 (하루 1회, Wi-Fi)
    implementation(libs.androidx.work.runtime.ktx)

    // Map + Location
    implementation(libs.naver.map.compose)
    implementation(libs.naver.map.location)
    implementation(libs.play.services.location)
    implementation(libs.kotlinx.coroutines.play.services)
    implementation(libs.accompanist.permissions)

    // Test
    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.org.json)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.ui.test.junit4)
    debugImplementation(libs.androidx.ui.tooling)
    debugImplementation(libs.androidx.ui.test.manifest)
}

// google-services.json 이 있을 때만 Firebase 플러그인 적용 (없으면 빌드는 정상, Firebase 비활성)
if (file("google-services.json").exists()) {
    apply(plugin = "com.google.gms.google-services")
    apply(plugin = "com.google.firebase.crashlytics")
    println("Firebase: google-services.json 발견 → Crashlytics/Analytics 활성화")
} else {
    println("Firebase: google-services.json 없음 → Firebase 비활성(앱은 정상 빌드)")
}
