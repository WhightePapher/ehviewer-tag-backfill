# 无反射、无序列化框架，保持默认规则即可。
-dontwarn org.jetbrains.annotations.**

# zip4j（导出加密）：纯 Java 库，没有反射，但 release 会 shrink；保住类名，
# 免得读回加密包时的模型类被裁掉（体积就几十 KB，不值得省）。
-keep class net.lingala.zip4j.** { *; }
