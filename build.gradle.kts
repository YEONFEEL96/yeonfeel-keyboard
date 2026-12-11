plugins {
    id("com.android.application") version "8.11.1" apply false
    id("com.android.library") version "8.11.1" apply false
    id("org.jetbrains.kotlin.android") version "2.3.21" apply false
}

// 릴리스 키스토어는 저장소 밖(~/.gradle/gradle.properties)에서 읽는다. 키보드와 ML Kit 애드온은
// 서명 권한으로 서로 연결되므로 모든 앱 모듈을 같은 키로 서명한다. 키가 없는 환경(포크·CI)에서는
// 디버그 서명으로 대체돼 빌드는 항상 가능하고, 두 앱도 같은 디버그 키로 맞춰진다.
val releaseStoreFile = providers.gradleProperty("YEONFEEL_RELEASE_STORE_FILE").orNull
subprojects {
    pluginManager.withPlugin("com.android.application") {
        extensions.configure<com.android.build.api.dsl.ApplicationExtension> {
            val releaseSigning = releaseStoreFile?.let { path ->
                signingConfigs.create("release") {
                    storeFile = this@subprojects.file(path)
                    storePassword = providers.gradleProperty("YEONFEEL_RELEASE_STORE_PASSWORD").get()
                    keyAlias = providers.gradleProperty("YEONFEEL_RELEASE_KEY_ALIAS").get()
                    keyPassword = providers.gradleProperty("YEONFEEL_RELEASE_KEY_PASSWORD").get()
                }
            }
            buildTypes.getByName("release") {
                signingConfig = releaseSigning ?: signingConfigs.getByName("debug")
            }
        }
    }
}

// 키보드는 네트워크 권한이 없어야 한다 — 네트워크가 필요한 ML Kit은 별도 애드온 앱이 맡는다.
// 라이브러리가 병합해 오는 권한도 잡도록, 변형마다 병합된 매니페스트를 검사해 check와 assemble에 건다.
project(":app") {
    pluginManager.withPlugin("com.android.application") {
        extensions.configure<com.android.build.api.variant.ApplicationAndroidComponentsExtension> {
            onVariants { variant ->
                // 태스크 동작에는 variant 객체 대신 이름만 넘긴다 (구성 캐시에 담을 수 있게).
                val variantLabel = variant.name
                val variantName = variantLabel.replaceFirstChar { it.uppercase() }
                val manifest = variant.artifacts.get(com.android.build.api.artifact.SingleArtifact.MERGED_MANIFEST)
                val marker = layout.buildDirectory.file("intermediates/no_network_permission/$variantLabel/verified")
                val verify = tasks.register("verify${variantName}NoNetworkPermission") {
                    group = "verification"
                    description = "Fails if the merged $variantLabel manifest requests a network permission."
                    inputs.file(manifest)
                    outputs.file(marker)
                    doLast {
                        val forbidden = setOf(
                            "android.permission.INTERNET",
                            "android.permission.ACCESS_NETWORK_STATE",
                        )
                        val androidNs = "http://schemas.android.com/apk/res/android"
                        val factory = javax.xml.parsers.DocumentBuilderFactory.newInstance().apply {
                            isNamespaceAware = true
                            setFeature("http://apache.org/xml/features/disallow-doctype-decl", true)
                        }
                        val document = factory.newDocumentBuilder().parse(manifest.get().asFile)
                        val requested = listOf("uses-permission", "uses-permission-sdk-23").flatMap { tag ->
                            val nodes = document.getElementsByTagName(tag)
                            (0 until nodes.length).map {
                                (nodes.item(it) as org.w3c.dom.Element).getAttributeNS(androidNs, "name")
                            }
                        }
                        val found = requested.filter { it in forbidden }
                        if (found.isNotEmpty()) {
                            throw GradleException(
                                "The keyboard's merged $variantLabel manifest requests $found. The keyboard must " +
                                    "stay network-free: add tools:node=\"remove\" for it in app/src/main/AndroidManifest.xml.",
                            )
                        }
                        marker.get().asFile.apply { parentFile.mkdirs() }.writeText("ok\n")
                    }
                }
                tasks.named("check") { dependsOn(verify) }
                // APK(assemble)와 AAB(bundle) 어느 쪽으로 만들어도 검사를 거친다.
                tasks.matching { it.name == "assemble$variantName" || it.name == "bundle$variantName" }
                    .configureEach { dependsOn(verify) }
            }
        }
    }
}
