# Add project specific ProGuard rules here.

# Local AI (llama.cpp JNI): keep the native-method owner so R8 doesn't rename the symbols the .so exports.
-keep class com.screenai.assistant.local.LlamaNative { *; }
-keepclasseswithmembernames class * { native <methods>; }
