# Markwon 会把“类型是 CorePlugin”的插件排到最前。R8 若把其他插件合并进 CorePlugin，
# 它们的样式会被默认样式覆盖（如 Mio 行内代码的圆角底色），所以禁止合并这个类。
-keep,allowobfuscation class io.noties.markwon.core.CorePlugin { *; }
