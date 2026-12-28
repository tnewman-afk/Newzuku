package moe.shizuku.manager.zuku

/** What an AI is said to be doing, in the words its own program has for it. They are names, and are not translated. */
object ZukuWords {

    private val DOING = (
        "Accomplishing Actioning Actualizing Baking Booping Brewing Calculating Cerebrating Channelling Churning Clauding " +
            "Coalescing Cogitating Combobulating Computing Concocting Conjuring Considering Contemplating Cooking Crafting " +
            "Creating Crunching Deciphering Deliberating Determining Discombobulating Divining Doing Effecting Elucidating " +
            "Enchanting Envisioning Finagling Flibbertigibbeting Forging Forming Frolicking Generating Germinating Hatching " +
            "Herding Honking Hustling Ideating Imagining Incubating Inferring Jiving Manifesting Marinating Meandering " +
            "Moseying Mulling Mustering Musing Noodling Percolating Perusing Philosophising Pondering Pontificating " +
            "Processing Puttering Puzzling Reticulating Ruminating Scheming Schlepping Shimmying Shucking Simmering " +
            "Smooshing Spelunking Spinning Stewing Sussing Synthesizing Thinking Tinkering Transmuting Unfurling " +
            "Unravelling Vibing Wandering Whirring Wibbling Working Wrangling"
        ).split(' ')

    private val DONE = listOf("Baked", "Brewed", "Churned", "Cogitated", "Cooked", "Crunched", "Worked")

    fun doing(ai: ZukuAi): String = if (ai == ZukuAi.CLAUDE) DOING.random() else "Working"

    fun done(ai: ZukuAi): String = if (ai == ZukuAi.CLAUDE) DONE.random() else "Worked"
}
