/*
 * Copyright 2025 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.protobuf)
  alias(libs.plugins.hilt.application)
  alias(libs.plugins.ksp)
  id("phoneagent.privacy-guard")
}

android {
  namespace = "com.google.ai.edge.gallery"
  compileSdk { this.version = release(37) { minorApiLevel = 1 } }

  defaultConfig {
    // PhoneAgent fork: own application id, so it installs next to upstream's app.
    applicationId = "io.github.monkeygamer2010.phoneagent"
    minSdk = 31
    targetSdk = 37
    // PhoneAgent fork: versionCode stays 46, the code every PhoneAgent build has had, so builds
    // of any branch install over each other in both directions (Android refuses a lower code,
    // and upstream's 60 would block going back). versionName is upstream's tag plus our suffix.
    versionCode = 46
    versionName = "1.0.25-phoneagent.1"

    // Needed for HuggingFace auth workflows.
    // Use the scheme of the "Redirect URLs" in HuggingFace app.
    manifestPlaceholders["appAuthRedirectScheme"] =
        "REPLACE_WITH_YOUR_REDIRECT_SCHEME_IN_HUGGINGFACE_APP"
    manifestPlaceholders["applicationName"] = "com.google.ai.edge.gallery.GalleryApplication"
    manifestPlaceholders["appIcon"] = "@mipmap/ic_launcher_phoneagent"

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  buildTypes {
    release {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("debug")
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  packaging { jniLibs { pickFirsts.add("**/liblitertlm_jni.so") } }
}

kotlin {
  compilerOptions {
    jvmTarget.set(JvmTarget.JVM_11)
    freeCompilerArgs.addAll("-Xskip-metadata-version-check")
  }
}

dependencies {
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.activity.compose)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.ui)
  implementation(libs.androidx.ui.graphics)
  implementation(libs.androidx.ui.tooling.preview)
  implementation(libs.androidx.material3)
  implementation(libs.androidx.compose.navigation)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.kotlin.reflect)
  implementation(libs.material.icon.extended)
  implementation(libs.androidx.work.runtime)
  implementation(libs.androidx.datastore)
  implementation(libs.com.google.code.gson)
  implementation(libs.androidx.lifecycle.process)
  implementation(libs.androidx.security.crypto)
  implementation(libs.androidx.webkit)
  implementation(libs.litertlm)
  implementation(libs.commonmark)
  implementation(libs.richtext)
  implementation(libs.camerax.core)
  implementation(libs.camerax.camera2)
  implementation(libs.camerax.lifecycle)
  implementation(libs.camerax.view)
  implementation(libs.openid.appauth)
  implementation(libs.androidx.splashscreen)
  implementation(libs.protobuf.javalite)
  implementation(libs.protobuf.kotlin.lite)
  implementation(libs.hilt.android)
  implementation(libs.hilt.navigation.compose)
  implementation(libs.androidx.exifinterface)
  implementation(libs.moshi.kotlin)
  ksp(libs.hilt.android.compiler)
  ksp("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0")
  annotationProcessor("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0")
  testImplementation(libs.junit)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.ui.test.junit4)
  androidTestImplementation(libs.hilt.android.testing)
  debugImplementation(libs.androidx.ui.tooling)
  debugImplementation(libs.androidx.ui.test.manifest)
  ksp(libs.moshi.kotlin.codegen)
  implementation(libs.mcp.kotlin.sdk)
  implementation(libs.ktor.client.android)
  implementation(libs.ktor.client.core)
  implementation(libs.tasks.vision)
  implementation(libs.tasks.retrieval)
  implementation(libs.androidx.media3.exoplayer)
  implementation(libs.androidx.media3.transformer)
  implementation(libs.androidx.media3.ui)
  implementation(libs.coil.compose)
  // PhoneAgent fork, upstream syncs 1.0.23 and 1.0.25: upstream also adds XR "projected", six
  // ML Kit GenAI libraries and MediaPipe tasks-audio and tasks-decision here. They serve the XR
  // language teacher, the voice features, AICore and Decision Lab, which are out of the build
  // (phoneagent-excluded-sources.txt), so they are left out.
  implementation(libs.androidx.pdf.core)
  implementation(libs.androidx.pdf.document.service)
}

configurations.all { resolutionStrategy.force("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0") }

protobuf {
  protoc { artifact = "com.google.protobuf:protoc:4.26.1" }
  generateProtoTasks {
    all().forEach { task ->
      task.builtins {
        create("java") { option("lite") }
        create("kotlin") { option("lite") }
      }
    }
  }
}

// PhoneAgent privacy contract (docs/NETWORK.md): MediaPipe ships Google's usage-stats uploader
// (Firebase datatransport, Clearcut backend). Drop the uploader and every Firebase artifact; the
// :telemetry-stub module provides no-op versions of the few runtime classes MediaPipe calls.
configurations.configureEach {
  exclude(group = "com.google.android.datatransport", module = "transport-runtime")
  exclude(group = "com.google.android.datatransport", module = "transport-backend-cct")
  exclude(group = "com.google.firebase")
}

dependencies {
  implementation(project(":telemetry-stub"))
  // SkillManager uses DocumentFile, which used to arrive transitively through Firebase.
  implementation(libs.androidx.documentfile)
}

// PhoneAgent: "ci" build type for the APKs that CI publishes. It installs next to a local debug
// build (".dev" suffix) and is release-like (not debuggable). It is signed with the keystore named
// by PHONEAGENT_KEYSTORE_FILE (CI decodes the KEYSTORE_B64 secret into it) plus KEYSTORE_PASSWORD,
// KEY_ALIAS and KEY_PASSWORD; without them it falls back to the debug key.
val ciKeystore = System.getenv("PHONEAGENT_KEYSTORE_FILE")?.let { file(it) }?.takeIf { it.isFile }
val ciSigningEnv = listOf("KEYSTORE_PASSWORD", "KEY_ALIAS", "KEY_PASSWORD").associateWith { System.getenv(it) }

android {
  signingConfigs {
    if (ciKeystore != null && ciSigningEnv.values.none { it.isNullOrEmpty() }) {
      create("ci") {
        storeFile = ciKeystore
        storePassword = ciSigningEnv.getValue("KEYSTORE_PASSWORD")
        keyAlias = ciSigningEnv.getValue("KEY_ALIAS")
        keyPassword = ciSigningEnv.getValue("KEY_PASSWORD")
      }
    }
  }
  buildTypes {
    create("ci") {
      initWith(getByName("release"))
      applicationIdSuffix = ".dev"
      versionNameSuffix = "-ci"
      matchingFallbacks += listOf("release")
      signingConfig = signingConfigs.findByName("ci") ?: signingConfigs.getByName("debug")
    }
  }
}

tasks.register("printCiSigning") {
  description = "Prints which key signs the ci build type (never the secrets themselves)."
  val usesKeystore = android.signingConfigs.findByName("ci") != null
  doLast { println(if (usesKeystore) "ci signing: keystore from secrets" else "ci signing: debug key (secrets not set)") }
}

// PhoneAgent fork: excluded upstream features (voice, XR language teacher, AICore).
// phoneagent-excluded-sources.txt is the one list of upstream files that are not built. They
// stay in the tree at upstream's paths; the app is built from filtered copies of src/main/java
// and src/main/assets without them, plus src/phoneagentStandins: the fork's inert stand-ins for
// the few types the rest of upstream's code still refers to. A stand-in has the same name as the
// excluded class, so compiling both would fail: a build that passes proves the file is not in it.
val excludedSourcesFile = layout.projectDirectory.file("phoneagent-excluded-sources.txt")
val excludedPatterns: List<String> =
  excludedSourcesFile.asFile.readLines().map { it.trim() }.filter { it.isNotEmpty() && !it.startsWith("#") }
require(excludedPatterns.all { it.startsWith("java/") || it.startsWith("assets/") }) {
  "phoneagent-excluded-sources.txt: every pattern starts with java/ or assets/"
}
val excludedJavaPatterns = excludedPatterns.filter { it.startsWith("java/") }.map { it.removePrefix("java/") }
val excludedAssetPatterns = excludedPatterns.filter { it.startsWith("assets/") }.map { it.removePrefix("assets/") }
val filteredMainSources = layout.buildDirectory.dir("phoneagent/filtered-src/main/java")
val filteredMainAssets = layout.buildDirectory.dir("phoneagent/filtered-src/main/assets")

val phoneagentFilterSources =
  tasks.register<Sync>("phoneagentFilterSources") {
    description = "Copies src/main/java and src/main/assets without the files in phoneagent-excluded-sources.txt."
    inputs.file(excludedSourcesFile)
    into(layout.buildDirectory.dir("phoneagent/filtered-src/main"))
    into("java") { from("src/main/java") { exclude(excludedJavaPatterns) } }
    into("assets") { from("src/main/assets") { exclude(excludedAssetPatterns) } }
  }

android {
  sourceSets.getByName("main") {
    val dirs = listOf(filteredMainSources.get().asFile, file("src/phoneagentStandins/java"))
    java.setSrcDirs(dirs)
    kotlin.setSrcDirs(dirs)
    assets.setSrcDirs(listOf(filteredMainAssets.get().asFile))
  }
  // PhoneAgent fork: in JVM unit tests android.util.Log and other framework stubs return defaults
  // instead of throwing, as on a phone where logging never fails. The hostile-archive tests
  // (HostileArchivesTest) run upstream's extractor, which logs a malformed archive and goes on.
  testOptions { unitTests.isReturnDefaultValues = true }
}

// PhoneAgent fork: since 0.20 LiteRT-LM's classes are compiled for Java 25, and unit tests run on the
// build's JDK (21 here and in CI), which refuses them. Unit tests get a copy of its jar with the
// class files' version number lowered to that JDK's; nothing else in them changes, and the APK is
// built from the original.
tasks.withType<Test>().configureEach {
  doFirst {
    val version = JavaVersion.current().majorVersion.toInt() + 44
    val lowered =
      classpath.files.filter { it.extension == "jar" && "/litertlm-android-" in it.invariantSeparatorsPath }.associateWith { jar ->
        temporaryDir.resolve("litertlm-${jar.parentFile.name}-${jar.name}").also { copy ->
          ZipFile(jar).use { zip ->
            ZipOutputStream(copy.outputStream().buffered()).use { out ->
              for (entry in zip.entries()) {
                val bytes = zip.getInputStream(entry).use { it.readBytes() }
                // Bytes 6 and 7 of a class file are its major version.
                if (entry.name.endsWith(".class") && bytes[7].toInt() > version) bytes[7] = version.toByte()
                out.putNextEntry(ZipEntry(entry.name))
                out.write(bytes)
                out.closeEntry()
              }
            }
          }
        }
      }
    classpath = files(classpath.files.map { lowered[it] ?: it })
  }
}

// Every compile, KSP, asset and lint task depends on preBuild, so the filtered copy is current.
tasks.named("preBuild") { dependsOn(phoneagentFilterSources) }

