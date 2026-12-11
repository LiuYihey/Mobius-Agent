# 仪器测试 APK 的 R8 规则
#
# 1. androidx.test / hilt-android-testing 的注解引用了只存在于 JDK 的类，
#    设备上用不到，R8 找不到就报「Missing class」。这里只压警告，不影响测试。
-dontwarn com.google.auto.value.AutoValue
-dontwarn com.google.errorprone.annotations.**
-dontwarn javax.lang.model.**

# 2. 测试类由 Hilt 生成的注入器实现 dagger.MembersInjector，
#    R8 会把它当成「没人用」删掉，结果测试类加载时 NoClassDefFoundError。
-keep class dagger.** { *; }
-keep class javax.inject.** { *; }
