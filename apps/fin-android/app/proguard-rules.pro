# kotlinx.serialization keeps generated serializers on the companion objects.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class **\$Companion {
    kotlinx.serialization.KSerializer serializer(...);
}
