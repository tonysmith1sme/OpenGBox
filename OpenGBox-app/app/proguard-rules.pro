# OpenGBox 混淆规则
#
# 容器大量使用反射（hidden API、框架服务代理、guest 组件），
# 这些名字一旦被 R8 改掉，运行期就找不到——所以按"反射入口必须保留"来写。

# ---- 容器自身的反射入口 ----
-keep class com.tony.opengbox.core.hook.** { *; }
-keep class com.tony.opengbox.core.runtime.ProxyActivity { *; }
-keep class com.tony.opengbox.core.gmscompat.GuestPackageManager { *; }
-keep class com.tony.opengbox.core.integrity.parcel.** { *; }

# PackageManager / ContextWrapper 的覆写方法由系统回调
-keepclassmembers class * extends android.content.pm.PackageManager { *; }
-keepclassmembers class * extends android.content.ContextWrapper { *; }

# 数据模型走 kotlinx/gson 式的字段名反射（当前未用，保留以防后续加序列化）
-keepclassmembers class com.tony.opengbox.core.model.** { *; }

# ---- 通用 ----
-keepattributes Signature,InnerClasses,EnclosingMethod,*Annotation*
-dontwarn org.jetbrains.annotations.**
-dontwarn kotlinx.coroutines.**

# Compose 自带规则已随库打包，这里不重复
