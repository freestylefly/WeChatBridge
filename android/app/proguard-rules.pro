# 微信流 release 的 R8 规则（A4.9）。
# 依赖库（kotlinx.serialization 1.7+、DataStore、Compose、Coil、AndroidX）自带 consumer 规则；
# 这里只补本项目自身需要的，以及对序列化的保守兜底——JSON 字段名要与 Mac / iOS 一致，
# 混淆掉 @Serializable 类会导致跨端清单（manifest.json、state.json、scenes.json…）读写失败。

# 崩溃栈可读：保留行号，源文件名统一成 SourceFile。
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# ---- kotlinx.serialization（:core 与 :app 的 @Serializable 类）----
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions, EnclosingMethod
-dontnote kotlinx.serialization.**

# 生成的 $serializer 与 Companion.serializer()
-keepclassmembers @kotlinx.serialization.Serializable class com.xiangming.wechatbridge.** {
    static ** Companion;
    static **$* *;
    *** Companion;
    kotlinx.serialization.KSerializer serializer(...);
}
-keepclassmembers class com.xiangming.wechatbridge.**$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class com.xiangming.wechatbridge.**$$serializer { *; }
# 枚举的 @SerialName 通过生成的描述符读取，保留枚举值名以防万一。
-keepclassmembers enum com.xiangming.wechatbridge.** {
    <fields>;
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# ---- Manifest 组件：activity-alias 的 targetActivity、receiver、provider ----
# AAPT 会为 Manifest 里的类生成 keep 规则；这里显式再写一遍，避免以后改成反射/字符串引用时漏掉。
-keep class com.xiangming.wechatbridge.App { <init>(); }
-keep class com.xiangming.wechatbridge.MainActivity { <init>(); }
-keep class com.xiangming.wechatbridge.receive.ShareReceiverActivity { <init>(); }
-keep class com.xiangming.wechatbridge.deliver.ShareFileProvider { <init>(); }
-keep class com.xiangming.wechatbridge.notify.CollectActionReceiver { <init>(); }

# ---- DataStore Preferences ----
# DataStore 的 protobuf-lite 实现靠字段名反射；库自带规则，这里兜底。
-keepclassmembers class * extends androidx.datastore.preferences.protobuf.GeneratedMessageLite {
    <fields>;
}

# ---- Compose ----
# Compose 运行时与 Material3 自带规则，无需额外配置。
