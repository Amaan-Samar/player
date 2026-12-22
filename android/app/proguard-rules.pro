# Keep kotlinx.serialization generated serializers if a release build ever enables shrinking.
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.**
-keepclassmembers class com.amaan.player.** {
    *** Companion;
}
