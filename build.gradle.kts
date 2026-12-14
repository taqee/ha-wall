plugins {
    id("com.android.application") version "9.1.1" apply false
    // Not applied: only pins the Kotlin compiler on the classpath for AGP's built-in Kotlin.
    id("org.jetbrains.kotlin.android") version "2.4.20" apply false
}
