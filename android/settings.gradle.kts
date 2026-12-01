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
        // Huawei Pencil Engine (Stift-Vorhersage), nur diese Gruppe
        maven("https://developer.huawei.com/repo/") { content { includeGroup("com.huawei.stylus") } }
    }
}
rootProject.name = "pdf-canvas"
include(":app")
