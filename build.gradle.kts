// 版本与 meowX-android 相同并钉住：新版工具链会抬高最低系统版本，升级前先确认安卓 6 还能用（Design/android-tv.md §3）
plugins {
    id("com.android.application") version "8.12.2" apply false
    id("org.jetbrains.kotlin.android") version "2.1.0" apply false
}
