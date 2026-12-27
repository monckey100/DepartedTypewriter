repositories {
    mavenLocal()
    maven("https://repo.extendedclip.com/content/repositories/placeholderapi/")
}

dependencies {
    compileOnly("me.clip:placeholderapi:2.11.6")
    // Hard: collect/deliver objectives count and take items only through DepartedItemCore.
    compileOnly("dev.departed:DepartedItemCore:0.1.0") { isTransitive = false }
    compileOnly(project(":BasicExtension"))
    compileOnly(files("C:/Users/Admin/Desktop/Minecraft Mods/GIT SERVER/DepartedServer/jars/DepartedNPC-1.0.0.jar"))
    compileOnly(files("C:/Users/Admin/Documents/minecraftplugins/DepartedCore/DepartedDungeons/target/DepartedDungeons-0.1.0-SNAPSHOT.jar"))
    compileOnly(files("C:/Users/Admin/Documents/minecraftplugins/DepartedCore/departedrpg/build/libs/DepartedRPG.jar"))
    compileOnly(files("C:/Users/Admin/Desktop/Minecraft Mods/GIT SERVER/DepartedServer/jars/DepartedLanguage-1.0.0.jar"))
    // Soft: QuestItemRegistry tells DepartedStorage which items quests take (its QuestItems service); no paper
    // dependency, the extension runs on a server without DepartedStorage.
    compileOnly(files("C:/Users/Admin/Desktop/Minecraft Mods/GIT SERVER/DepartedServer/jars/DepartedStorage.jar"))
}

typewriter {
    namespace = "departed"

    extension {
        name = "DepartedObjectives"
        shortDescription = "Departed quest objectives and global objective guidance."
        description = """
            DepartedObjectives adds objective-owned quest progress, completion triggers,
            DepartedRPG quest integration, and a simple %objective% PlaceholderAPI hook.
        """.trimIndent()
        engineVersion = file("../../version.txt").readText().trim()
        channel = com.typewritermc.moduleplugin.ReleaseChannel.NONE

        dependencies {
            dependency("typewritermc", "Basic")
        }

        paper {
            dependency("PlaceholderAPI")
            dependency("DepartedRPG")
            dependency("DepartedMobs")
            dependency("DepartedDungeons")
            dependency("DepartedNPC")
            dependency("DepartedItemCore")
        }
    }
}

kotlin {
    jvmToolchain(21)
}
