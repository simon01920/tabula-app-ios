-keep class sk.simondev.tabula.l10n.R$* { *; }
# ML Kit makes its parts by reflection, but its own rule keeps only the classes: R8 drops the constructors, and reading a photo or QR code crashes.
-keepclassmembers class * implements com.google.firebase.components.ComponentRegistrar { <init>(); }
