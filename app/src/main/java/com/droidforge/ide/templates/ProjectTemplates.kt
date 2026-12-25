package com.droidforge.ide.templates

import com.droidforge.ide.model.IdeProject
import com.droidforge.ide.model.ProjectType
import java.io.File

object ProjectTemplates {

    fun generateFiles(project: IdeProject) {
        val root = project.rootDir
        root.mkdirs()
        when (project.type) {
            ProjectType.JAVA_VIEWS -> generateJavaViews(project, root)
            ProjectType.KOTLIN_COMPOSE -> generateKotlinCompose(project, root)
            ProjectType.KOTLIN_VIEWS -> generateKotlinViews(project, root)
            ProjectType.WEBVIEW_APP -> generateWebViewApp(project, root)
        }
        writeCloudWorkflow(project, root)
    }

    private fun pkgPath(pkg: String) = pkg.replace('.', '/')

    private fun write(root: File, relPath: String, content: String) {
        val file = File(root, relPath)
        file.parentFile?.mkdirs()
        file.writeText(content.trimStart())
    }

    private fun generateJavaViews(p: IdeProject, root: File) {
        val pp = pkgPath(p.packageName)

        write(root, "settings.gradle", """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "${p.name}"
include ':app'
""")

        write(root, "build.gradle", """
plugins {
    id 'com.android.application' version '8.5.2' apply false
}
""")

        write(root, "gradle.properties", """
org.gradle.jvmargs=-Xmx1536m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
""")

        write(root, "app/build.gradle", """
plugins {
    id 'com.android.application'
}

android {
    namespace '${p.packageName}'
    compileSdk ${p.targetSdk}

    defaultConfig {
        applicationId '${p.packageName}'
        minSdk ${p.minSdk}
        targetSdk ${p.targetSdk}
        versionCode ${p.versionCode}
        versionName '${p.versionName}'
    }

    buildTypes {
        release {
            minifyEnabled false
        }
    }

    compileOptions {
        sourceCompatibility JavaVersion.VERSION_11
        targetCompatibility JavaVersion.VERSION_11
    }
}

dependencies {
}
""")

        write(root, "app/src/main/AndroidManifest.xml", """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="${p.packageName}">

    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:theme="@style/AppTheme">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""")

        write(root, "app/src/main/res/values/strings.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">${escapeXml(p.name)}</string>
    <string name="welcome_title">Xin chào từ ${escapeXml(p.name)}!</string>
    <string name="btn_count">Nhấn để đếm</string>
</resources>
""")

        write(root, "app/src/main/res/values/colors.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <color name="primary">${p.accentColor}</color>
    <color name="bg_dark">#0D1117</color>
    <color name="surface">#161B22</color>
    <color name="text_primary">#E6EDF3</color>
    <color name="text_secondary">#9BA7B4</color>
</resources>
""")

        write(root, "app/src/main/res/values/styles.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="AppTheme" parent="android:Theme.DeviceDefault.NoActionBar">
        <item name="android:colorPrimary">@color/primary</item>
        <item name="android:statusBarColor">@color/bg_dark</item>
        <item name="android:windowBackground">@color/bg_dark</item>
    </style>
</resources>
""")

        write(root, "app/src/main/res/layout/activity_main.xml", """
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:orientation="vertical"
    android:gravity="center"
    android:padding="24dp"
    android:background="#0D1117">

    <TextView
        android:id="@+id/tvTitle"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:text="${escapeXml(p.name)}"
        android:textSize="26sp"
        android:textStyle="bold"
        android:textColor="#E6EDF3" />

    <TextView
        android:id="@+id/tvCounter"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="16dp"
        android:text="Số lần nhấn: 0"
        android:textSize="18sp"
        android:textColor="#9BA7B4" />

    <Button
        android:id="@+id/btnClick"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="24dp"
        android:text="Tăng bộ đếm"
        android:backgroundTint="${p.accentColor}"
        android:textColor="#FFFFFF" />

</LinearLayout>
""")

        write(root, "app/src/main/java/$pp/MainActivity.java", """
package ${p.packageName};

import android.app.Activity;
import android.os.Bundle;
import android.widget.Button;
import android.widget.TextView;
import android.widget.Toast;

public class MainActivity extends Activity {

    private int count = 0;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        TextView tvCounter = findViewById(R.id.tvCounter);
        Button btnClick = findViewById(R.id.btnClick);

        btnClick.setOnClickListener(v -> {
            count++;
            tvCounter.setText("Số lần nhấn: " + count);
            if (count % 5 == 0) {
                Toast.makeText(this, "Tuyệt vời! Bạn đã nhấn " + count + " lần.", Toast.LENGTH_SHORT).show();
            }
        });
    }
}
""")
    }

    private fun generateKotlinViews(p: IdeProject, root: File) {
        val pp = pkgPath(p.packageName)

        write(root, "settings.gradle.kts", """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "${p.name}"
include(":app")
""")

        write(root, "build.gradle.kts", """
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
}
""")

        write(root, "gradle.properties", """
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
""")

        write(root, "app/build.gradle.kts", """
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "${p.packageName}"
    compileSdk = ${p.targetSdk}

    defaultConfig {
        applicationId = "${p.packageName}"
        minSdk = ${p.minSdk}
        targetSdk = ${p.targetSdk}
        versionCode = ${p.versionCode}
        versionName = "${p.versionName}"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
}
""")

        write(root, "app/src/main/AndroidManifest.xml", """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:theme="@style/Theme.App">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""")

        write(root, "app/src/main/res/values/strings.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">${escapeXml(p.name)}</string>
</resources>
""")

        write(root, "app/src/main/res/values/styles.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="Theme.App" parent="Theme.Material3.Dark.NoActionBar">
        <item name="colorPrimary">${p.accentColor}</item>
    </style>
</resources>
""")

        write(root, "app/src/main/res/layout/activity_main.xml", """
<?xml version="1.0" encoding="utf-8"?>
<LinearLayout xmlns:android="http://schemas.android.com/apk/res/android"
    android:layout_width="match_parent"
    android:layout_height="match_parent"
    android:orientation="vertical"
    android:gravity="center"
    android:padding="24dp"
    android:background="#0D1117">

    <TextView
        android:id="@+id/tvTitle"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:text="${escapeXml(p.name)}"
        android:textSize="26sp"
        android:textStyle="bold"
        android:textColor="#E6EDF3" />

    <TextView
        android:id="@+id/tvSubtitle"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="12dp"
        android:text="Xây dựng bằng Kotlin + Material 3"
        android:textSize="16sp"
        android:textColor="#9BA7B4" />

    <Button
        android:id="@+id/btnAction"
        android:layout_width="wrap_content"
        android:layout_height="wrap_content"
        android:layout_marginTop="24dp"
        android:text="Bắt đầu"
        android:backgroundTint="${p.accentColor}"
        android:textColor="#FFFFFF" />
</LinearLayout>
""")

        write(root, "app/src/main/java/$pp/MainActivity.kt", """
package ${p.packageName}

import android.os.Bundle
import android.widget.Button
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity

class MainActivity : AppCompatActivity() {

    private var clicks = 0

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        val subtitle = findViewById<TextView>(R.id.tvSubtitle)
        val button = findViewById<Button>(R.id.btnAction)

        button.setOnClickListener {
            clicks++
            subtitle.text = "Bạn đã tương tác ${'$'}clicks lần"
        }
    }
}
""")
    }

    private fun generateKotlinCompose(p: IdeProject, root: File) {
        val pp = pkgPath(p.packageName)

        write(root, "settings.gradle.kts", """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "${p.name}"
include(":app")
""")

        write(root, "build.gradle.kts", """
plugins {
    id("com.android.application") version "8.5.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.1.0" apply false
}
""")

        write(root, "gradle.properties", """
org.gradle.jvmargs=-Xmx2048m -Dfile.encoding=UTF-8
android.useAndroidX=true
android.nonTransitiveRClass=true
""")

        write(root, "app/build.gradle.kts", """
plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
}

android {
    namespace = "${p.packageName}"
    compileSdk = ${p.targetSdk}

    defaultConfig {
        applicationId = "${p.packageName}"
        minSdk = ${p.minSdk}
        targetSdk = ${p.targetSdk}
        versionCode = ${p.versionCode}
        versionName = "${p.versionName}"
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation(platform("androidx.compose:compose-bom:2024.12.01"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.ui:ui-tooling-preview")
}
""")

        write(root, "app/src/main/AndroidManifest.xml", """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:theme="@android:style/Theme.Material.NoActionBar">
        <activity
            android:name=".MainActivity"
            android:exported="true">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""")

        write(root, "app/src/main/res/values/strings.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">${escapeXml(p.name)}</string>
</resources>
""")

        write(root, "app/src/main/java/$pp/MainActivity.kt", """
package ${p.packageName}

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface(modifier = Modifier.fillMaxSize()) {
                    HomeScreen()
                }
            }
        }
    }
}

@Composable
fun HomeScreen() {
    var count by remember { mutableIntStateOf(0) }
    Column(
        modifier = Modifier.fillMaxSize().padding(24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text("${p.name}", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(12.dp))
        Text("Jetpack Compose • Count: ${'$'}count", style = MaterialTheme.typography.bodyLarge)
        Spacer(Modifier.height(24.dp))
        Button(onClick = { count++ }) {
            Text("Tăng số đếm")
        }
    }
}
""")
    }

    private fun generateWebViewApp(p: IdeProject, root: File) {
        val pp = pkgPath(p.packageName)

        write(root, "settings.gradle", """
pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "${p.name}"
include ':app'
""")

        write(root, "build.gradle", """
plugins {
    id 'com.android.application' version '8.5.2' apply false
}
""")

        write(root, "app/build.gradle", """
plugins {
    id 'com.android.application'
}

android {
    namespace '${p.packageName}'
    compileSdk ${p.targetSdk}
    defaultConfig {
        applicationId '${p.packageName}'
        minSdk ${p.minSdk}
        targetSdk ${p.targetSdk}
        versionCode ${p.versionCode}
        versionName '${p.versionName}'
    }
    compileOptions {
        sourceCompatibility JavaVersion.VERSION_11
        targetCompatibility JavaVersion.VERSION_11
    }
}
""")

        write(root, "app/src/main/AndroidManifest.xml", """
<?xml version="1.0" encoding="utf-8"?>
<manifest xmlns:android="http://schemas.android.com/apk/res/android"
    package="${p.packageName}">

    <uses-permission android:name="android.permission.INTERNET" />

    <application
        android:allowBackup="true"
        android:label="@string/app_name"
        android:theme="@style/AppTheme"
        android:usesCleartextTraffic="true">
        <activity
            android:name=".MainActivity"
            android:exported="true"
            android:configChanges="orientation|screenSize|keyboardHidden">
            <intent-filter>
                <action android:name="android.intent.action.MAIN" />
                <category android:name="android.intent.category.LAUNCHER" />
            </intent-filter>
        </activity>
    </application>
</manifest>
""")

        write(root, "app/src/main/res/values/strings.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <string name="app_name">${escapeXml(p.name)}</string>
</resources>
""")

        write(root, "app/src/main/res/values/styles.xml", """
<?xml version="1.0" encoding="utf-8"?>
<resources>
    <style name="AppTheme" parent="android:Theme.DeviceDefault.NoActionBar">
        <item name="android:statusBarColor">#0D1117</item>
        <item name="android:windowBackground">#0D1117</item>
    </style>
</resources>
""")

        write(root, "app/src/main/java/$pp/MainActivity.java", """
package ${p.packageName};

import android.annotation.SuppressLint;
import android.app.Activity;
import android.os.Bundle;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

public class MainActivity extends Activity {

    private WebView webView;

    @SuppressLint("SetJavaScriptEnabled")
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        webView = new WebView(this);
        WebSettings settings = webView.getSettings();
        settings.setJavaScriptEnabled(true);
        settings.setDomStorageEnabled(true);
        settings.setAllowFileAccess(true);

        webView.setWebViewClient(new WebViewClient());
        webView.setWebChromeClient(new WebChromeClient());
        webView.addJavascriptInterface(new AndroidBridge(), "Android");
        webView.loadUrl("file:///android_asset/www/index.html");
        setContentView(webView);
    }

    @Override
    public void onBackPressed() {
        if (webView != null && webView.canGoBack()) {
            webView.goBack();
        } else {
            super.onBackPressed();
        }
    }

    public class AndroidBridge {
        @JavascriptInterface
        public void showToast(String message) {
            runOnUiThread(() -> Toast.makeText(MainActivity.this, message, Toast.LENGTH_SHORT).show());
        }
    }
}
""")

        write(root, "app/src/main/assets/www/index.html", """
<!DOCTYPE html>
<html lang="vi">
<head>
  <meta charset="UTF-8" />
  <meta name="viewport" content="width=device-width, initial-scale=1.0" />
  <title>${escapeXml(p.name)}</title>
  <link rel="stylesheet" href="styles.css" />
</head>
<body>
  <main class="card">
    <span class="badge">WebView APK</span>
    <h1>${escapeXml(p.name)}</h1>
    <p>Ứng dụng HTML/CSS/JS đóng gói thành APK gốc qua DroidForge IDE.</p>
    <div class="counter" id="count">0</div>
    <div class="actions">
      <button id="btnAdd">+1</button>
      <button class="secondary" id="btnToast">Gọi Native Toast</button>
    </div>
  </main>
  <script src="app.js"></script>
</body>
</html>
""")

        write(root, "app/src/main/assets/www/styles.css", """
* { box-sizing: border-box; margin: 0; padding: 0; font-family: system-ui, sans-serif; }
body {
  min-height: 100vh;
  display: grid;
  place-items: center;
  background: radial-gradient(circle at top, #1b3258, #0d1117 65%);
  color: #e6edf3;
  padding: 20px;
}
.card {
  width: 100%;
  max-width: 380px;
  background: rgba(22, 27, 34, 0.92);
  border: 1px solid #303846;
  border-radius: 20px;
  padding: 28px;
  text-align: center;
  box-shadow: 0 20px 50px rgba(0, 0, 0, 0.45);
}
.badge {
  display: inline-block;
  padding: 4px 12px;
  border-radius: 999px;
  background: rgba(76, 141, 255, 0.2);
  color: #7ab3ff;
  font-size: 12px;
  font-weight: 600;
  margin-bottom: 14px;
}
h1 { font-size: 24px; margin-bottom: 8px; }
p { color: #9ba7b4; font-size: 14px; line-height: 1.5; }
.counter { font-size: 56px; font-weight: 800; margin: 22px 0; color: #3fb950; }
.actions { display: flex; gap: 10px; justify-content: center; }
button {
  border: none;
  border-radius: 12px;
  padding: 12px 18px;
  font-size: 15px;
  font-weight: 600;
  cursor: pointer;
  background: ${p.accentColor};
  color: white;
}
button.secondary { background: #262e3a; color: #e6edf3; }
""")

        write(root, "app/src/main/assets/www/app.js", """
let count = 0;
const countEl = document.getElementById('count');
document.getElementById('btnAdd').addEventListener('click', () => {
  count++;
  countEl.textContent = count;
});
document.getElementById('btnToast').addEventListener('click', () => {
  const msg = 'Xin chào từ JavaScript! Count = ' + count;
  if (window.Android && window.Android.showToast) {
    window.Android.showToast(msg);
  } else {
    alert(msg);
  }
});
""")
    }

    private fun writeCloudWorkflow(p: IdeProject, root: File) {
        write(root, ".github/workflows/android-build.yml", """
name: DroidForge Cloud APK Build

on:
  workflow_dispatch:
    inputs:
      build_type:
        description: 'Build type (debug or release)'
        required: false
        default: 'debug'

jobs:
  build-apk:
    runs-on: ubuntu-latest
    steps:
      - name: Checkout project
        uses: actions/checkout@v4

      - name: Set up JDK 17
        uses: actions/setup-java@v4
        with:
          distribution: 'temurin'
          java-version: '17'

      - name: Setup Gradle
        uses: gradle/actions/setup-gradle@v4
        with:
          gradle-version: '8.8'

      - name: Build APK
        run: |
          if [ "${'$'}{{ github.event.inputs.build_type }}" = "release" ]; then
            gradle assembleRelease --no-daemon --stacktrace
          else
            gradle assembleDebug --no-daemon --stacktrace
          fi

      - name: Upload APK Artifact
        uses: actions/upload-artifact@v4
        with:
          name: app-apk
          path: app/build/outputs/apk/**/*.apk
          if-no-files-found: error
""")
    }

    private fun escapeXml(s: String): String =
        s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
}
