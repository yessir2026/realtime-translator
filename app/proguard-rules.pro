# 保留序列化数据类
-keep class com.example.translator.**.*Dto { *; }
-keep class com.example.translator.**.*Response { *; }
-keep class com.example.translator.**.*Request { *; }
-dontwarn okhttp3.internal.**
