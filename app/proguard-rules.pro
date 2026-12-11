# Mobius ProGuard 规则

# ===== Room =====
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-keep class androidx.room.* { *; }

# ===== Hilt / Dagger =====
-keep class dagger.hilt.** { *; }
# dagger 核心接口（MembersInjector 等）会被 R8 当成「没人用」删掉，
# 仪器测试的注入器在运行时还要用，必须留着。
-keep class dagger.** { *; }
-keep class javax.inject.** { *; }
-keep class * extends dagger.hilt.android.internal.lifecycle.HiltViewModelFactory$ViewModelFactoriesEntryPoint { *; }
-keep class * extends androidx.lifecycle.ViewModel { *; }
-keep @dagger.hilt.android.HiltAndroidApp class *
-keep @dagger.hilt.android.AndroidEntryPoint class *
-keep @dagger.hilt.android.lifecycle.HiltViewModel class *

# ===== Kotlin Coroutines =====
-keep class kotlinx.coroutines.** { *; }

# ===== Lottie =====
-keep class com.airbnb.lottie.** { *; }
-dontwarn com.airbnb.lottie.**

# ===== Compose =====
-keep class androidx.compose.** { *; }

# ===== Media3 / ExoPlayer（视频播放，修复 P0-4 release 崩溃） =====
# ExoPlayer/Media3 内部大量使用反射实例化 Renderer，必须保留
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**
-keep class com.google.android.exoplayer2.** { *; }
-dontwarn com.google.android.exoplayer2.**

# ===== 旧系统组件名（无障碍设置 / 闹钟 / JobScheduler / 开机广播） =====
-keep class com.deepfocus.app.MainActivity { *; }
-keep class com.deepfocus.app.accessibility.AppMonitorService { *; }
-keep class com.deepfocus.app.service.DeepFocusService { *; }
-keep class com.deepfocus.app.service.KeepAliveJobService { *; }
-keep class com.deepfocus.app.service.BootReceiver { *; }
-keep class com.deepfocus.app.service.ServiceRestartReceiver { *; }
-keep class com.deepfocus.app.pet.PetBootReceiver { *; }
-keep class com.deepfocus.app.pet.PetBootActivity { *; }

# ===== 应用实体类和 DAO（Room 反射需要） =====
-keep class com.mobius.agent.data.local.entity.** { *; }
-keep class com.mobius.agent.data.local.dao.** { *; }

# ===== 保留反射调用的类（Hilt 生成的基类需要） =====
-keepattributes *Annotation*
-keepattributes Signature
-keepattributes InnerClasses
-keepattributes EnclosingMethod

# ===== 动画动作库 =====
# 动作 id 是资源文件名的组成部分（{序号}_{id}.webp），
# 虽然是字符串常量不会被改，但枚举本身要留着，
# 否则 R8 可能内联掉，导致动作库在运行时拿不到。
-keep class com.mobius.agent.pet.PetAction { *; }
-keep class com.mobius.agent.pet.PetActionLibrary { *; }
-keep class com.mobius.agent.pet.PetActionTag { *; }
-keep class com.mobius.agent.data.FishAnimationCatalog { *; }
