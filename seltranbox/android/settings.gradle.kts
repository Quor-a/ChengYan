pluginManagement {
    repositories { google(); mavenCentral(); gradlePluginPortal() }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories { google(); mavenCentral() }
}
rootProject.name = "SeltranBox"

// 依赖方向（单向）：app → host/packager/api/runtime/debug-bridge → channel → core
include(
    ":app",
    ":core:model",
    ":core:bridge",
    ":runtime",
    ":runtime:rhino",
    ":channel",
    ":api",
    ":packager",
    ":host",
    ":inrt",
    ":debug-bridge",
)
