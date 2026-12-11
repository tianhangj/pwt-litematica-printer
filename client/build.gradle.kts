plugins {
    id("com.replaymod.preprocess-root")
}

preprocess {
    strictExtraMappings.set(false)

    val mc260102 = createNode("26.1.2", 260102, "mojang")
    val mc260200 = createNode("26.2", 260200, "mojang")
    val mc260300 = createNode("26.3", 260300, "mojang")

    mc260102.link(mc260200, null)
    mc260200.link(mc260300, null)

    for (node in getNodes()) {
        findProject(node.project)?.extra?.set("mcVersionInt", node.mcVersion)
    }
}
