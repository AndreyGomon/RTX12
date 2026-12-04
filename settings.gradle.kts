rootProject.name = "rtx12"

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
    }
}

include(
    ":core:model",
    ":core:joystick",
    ":data:joystick-linux",
    ":data:joystick",
    ":data:udp",
    ":feature:joystick",
    ":apps:transmitter",
    ":apps:receiver",
)
