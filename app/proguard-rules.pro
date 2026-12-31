# Keep persisted enum names and serialization metadata intact under R8 Full Mode.
-keepnames enum io.github.nomadcxx.duck.Kind
-keepnames enum io.github.nomadcxx.duck.Tab
-keepnames enum io.github.nomadcxx.duck.Route
-keepnames enum io.github.nomadcxx.duck.AbookBoard
-keepnames enum io.github.nomadcxx.duck.GrabState
-keepclassmembers enum io.github.nomadcxx.duck.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
