# kotlinx.serialization: keep generated serializers for our data classes.
-keepattributes *Annotation*, InnerClasses
-keep,includedescriptorclasses class com.kevinhorecka.pulse.**$$serializer { *; }
-keepclassmembers class com.kevinhorecka.pulse.** { *** Companion; }
-keepclasseswithmembers class com.kevinhorecka.pulse.** { kotlinx.serialization.KSerializer serializer(...); }
