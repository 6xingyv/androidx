# Compose Desktop source build

The root Gradle build remains the existing AndroidX Compose Android build, including
its three Android changes. Compose Desktop uses JetBrains' independent Gradle root,
without sharing the Android build's settings, Gradle wrapper, or Android-only variants.

From this repository's root, initialize the pinned source and build the Desktop UI:

    git submodule update --init -- desktop/compose-multiplatform-core

On Windows:

    .\desktop\compose-multiplatform-core\gradlew.bat -p desktop\compose-multiplatform-core -Pcompose.platforms=jvm :compose:ui:ui:desktopJar

On macOS or Linux:

    ./desktop/compose-multiplatform-core/gradlew -p desktop/compose-multiplatform-core -Pcompose.platforms=jvm :compose:ui:ui:desktopJar

Use a complete JDK 21 for the upstream build (JAVA_HOME and ANDROIDX_JDK21), with
the Android SDK available as detailed in the nested MULTIPLATFORM.md. This builds a
JVM artifact only; it does not select it at application runtime or run tests.

The nested commit is 5beab6fbe9e4202a344472c9fc46e83701a7ebf1, based on official
JetBrains Compose Multiplatform Core 1.12.2 source 5f017375d926c73f1937408601b6cb28c12a8812.
It is reachable from this same branch's second-parent history, so the submodule needs
no additional release branch and retains the exact source. This is an intentionally
separate tree, not a merge of conflicting JetBrains and AndroidX files. The nested
Desktop commit does not reference the entry here, so there is no recursive cycle.
