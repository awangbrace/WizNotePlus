# Keep Retrofit / Gson DTOs
-keep class com.awangbrace.wiznote.data.api.** { *; }

# Keep JNI bridge class and Gson DTOs for shared Rust note-core
-keep class com.awangbrace.wiznote.data.nativecore.** { *; }
