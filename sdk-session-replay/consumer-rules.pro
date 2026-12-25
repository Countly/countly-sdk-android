# Shipped inside the AAR and applied to the integrating app's R8 run.
#
# The recorder tells maps, videos, camera previews, other UI toolkits, scroll containers and vector icons by the names of
# their classes, as the app may not have those libraries. Renamed, their contents could be read as ordinary views. The
# names are kept; what is not used is still removed.
-keepnames class * extends android.view.View
-keepnames class * extends android.graphics.drawable.Drawable
