pluginManagement { repositories { google(); mavenCentral(); gradlePluginPortal() } }
dependencyResolutionManagement { repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS); repositories { google(); mavenCentral() } }
rootProject.name = "PocketBotwinV2"
include(":app")
include(":core:model")
include(":core:contracts")
include(":core:testing")
include(":core:designsystem")
include(":core:security")
include(":core:network")
include(":core:platform")
include(":core:diagnostics")
include(":runtime:chat")
include(":runtime:phonebroker")
include(":runtime:sync")
include(":adapter:hermes")
include(":adapter:companion")
include(":adapter:directllm")
include(":adapter:stt:android")
include(":adapter:stt:whisper")
include(":adapter:tts:android")
include(":adapter:tts:elevenlabs")
include(":adapter:tts:remote")
include(":adapter:harness")
include(":feature:home")
include(":feature:calendar")
include(":feature:lists")
include(":feature:notes")
include(":feature:contacts")
include(":feature:settings")
include(":feature:capture")
include(":feature:meetings")

include(":adapter:v2")
include(":adapter:ring")
include(":feature:health")

include(":feature:shopping")

include(":feature:workout")

include(":adapter:morningwire")
include(":feature:news")

include(":adapter:govee")
include(":adapter:govee:ble")
include(":feature:lights")

include(":feature:breathing")
include(":adapter:spirometer:mir")

include(":feature:skills")
include(":feature:passwordmanager")
include(":feature:transfer")
include(":adapter:archive")

include(":adapter:scale")
include(":adapter:healthserver")

include(":adapter:ihealth")
