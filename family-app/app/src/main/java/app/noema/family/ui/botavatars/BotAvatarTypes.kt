package app.noema.family.ui.botavatars

/** The eighteen body shapes, ported from BotAvatarsKit. */
enum class BotAvatarType(val key: String) {
    CLOVER("clover"),
    FLOWER("flower"),
    TRIANGLE("triangle"),
    SQUARE("square"),
    BLOB("blob"),
    GHOST("ghost"),
    CIRCLE("circle"),
    DROP("drop"),
    STAR("star"),
    DROID("droid"),
    MECH("mech"),
    ALIEN("alien"),
    HEXAGON("hexagon"),
    CAT("cat"),
    CLOUD("cloud"),
    PILL("pill"),
    PEBBLE("pebble"),
    PUDDLE("puddle");

    val preset: BotAvatarPreset get() = botAvatarPresets.getValue(this)
    val paletteColor: BotColor get() = preset.color
}

/** Face style: eyes only, or eyes + animated morphing mouth. */
enum class BotAvatarFace {
    EYES,
    MOUTH,
}

/** What the bot is doing. Each state is a pose plus its own motion. */
enum class BotAvatarState(val label: String) {
    DEFAULT("idle"),
    WORKING("working"),
    SLEEPING("sleeping"),
}

/** How the body is lit. */
enum class BotAvatarShading {
    PLASTIC,
    CRISP,
    SMOOTH,
    FLAT,
}

/** How the landing squash of a jump plays out. */
enum class BotAvatarSquashEase {
    SHARP,
    PULSE,
    SOFT,
    BOUNCY,
}

data class BotAvatarPreset(
    val label: String,
    val color: BotColor,
    val face: BotAvatarFace = BotAvatarFace.EYES,
    val faceX: Double = 50.0,
    val faceY: Double = 50.0,
    val faceScale: Double = 1.0,
)

/**
 * The eighteen types, harmonised with NOEMA's warm editorial palette
 * (tangerine orange, calm sage green, twilight indigo, warm honey, soft terracotta, teal, and sand).
 */
val botAvatarPresets: Map<BotAvatarType, BotAvatarPreset> = mapOf(
    BotAvatarType.CLOVER to BotAvatarPreset("Clover", BotColor.fromHex("#F28C28"), BotAvatarFace.EYES, 50.0, 50.0, 1.0),
    BotAvatarType.FLOWER to BotAvatarPreset("Flower", BotColor.fromHex("#E6826E"), BotAvatarFace.EYES, 50.0, 51.0, 0.95),
    BotAvatarType.TRIANGLE to BotAvatarPreset("Triangle", BotColor.fromHex("#D98A2B"), BotAvatarFace.EYES, 50.0, 61.0, 0.9),
    BotAvatarType.SQUARE to BotAvatarPreset("Square", BotColor.fromHex("#C9523E"), BotAvatarFace.EYES, 50.0, 50.0, 1.0),
    BotAvatarType.BLOB to BotAvatarPreset("Blob", BotColor.fromHex("#3E8E62"), BotAvatarFace.EYES, 49.5, 50.0, 1.0),
    BotAvatarType.GHOST to BotAvatarPreset("Ghost", BotColor.fromHex("#EDE2D2"), BotAvatarFace.EYES, 50.0, 48.0, 0.95),
    BotAvatarType.CIRCLE to BotAvatarPreset("Circle", BotColor.fromHex("#5A64B5"), BotAvatarFace.EYES, 50.0, 50.0, 1.0),
    BotAvatarType.DROP to BotAvatarPreset("Drop", BotColor.fromHex("#258496"), BotAvatarFace.EYES, 50.0, 62.0, 0.9),
    BotAvatarType.STAR to BotAvatarPreset("Star", BotColor.fromHex("#E8B44C"), BotAvatarFace.EYES, 50.0, 52.0, 0.82),
    BotAvatarType.DROID to BotAvatarPreset("Droid", BotColor.fromHex("#647299"), BotAvatarFace.EYES, 50.0, 60.0, 0.95),
    BotAvatarType.MECH to BotAvatarPreset("Mech", BotColor.fromHex("#467F85"), BotAvatarFace.EYES, 50.0, 59.0, 1.0),
    BotAvatarType.ALIEN to BotAvatarPreset("Alien", BotColor.fromHex("#6DA35C"), BotAvatarFace.EYES, 50.0, 45.0, 1.05),
    BotAvatarType.HEXAGON to BotAvatarPreset("Hexagon", BotColor.fromHex("#DE7F35"), BotAvatarFace.EYES, 50.0, 50.0, 0.95),
    BotAvatarType.CAT to BotAvatarPreset("Cat", BotColor.fromHex("#E8BA6B"), BotAvatarFace.EYES, 50.0, 58.0, 1.0),
    BotAvatarType.CLOUD to BotAvatarPreset("Cloud", BotColor.fromHex("#5763B3"), BotAvatarFace.EYES, 50.0, 58.0, 0.95),
    BotAvatarType.PILL to BotAvatarPreset("Pill", BotColor.fromHex("#2E7D4F"), BotAvatarFace.EYES, 50.0, 50.0, 0.9),
    BotAvatarType.PEBBLE to BotAvatarPreset("Pebble", BotColor.fromHex("#EB9D64"), BotAvatarFace.EYES, 50.0, 50.0, 0.95),
    BotAvatarType.PUDDLE to BotAvatarPreset("Puddle", BotColor.fromHex("#D95E38"), BotAvatarFace.EYES, 50.0, 50.0, 0.95),
)

/** Jump physics parameters for idle flips and tap pokes. */
data class BotAvatarJumpConfig(
    val height: Double = 26.0,
    val time: Double = 0.68,
    val stretch: Double = 1.0,
    val squash: Double = 1.15,
    val squashTime: Double = 0.37,
    val squashEase: BotAvatarSquashEase = BotAvatarSquashEase.PULSE,
    val clickSquashTime: Double = 0.24,
    val spin: Double = 1.0,
    val lean: Double = 6.0,
    val every: Double = 8.0,
    val land: Double = 0.0,
) {
    companion object {
        val Defaults = BotAvatarJumpConfig()
    }
}

/** Optional spin whirl ring. Off by default. */
data class BotAvatarWhirl(
    val strength: Double = 0.0,
    val size: Double = 1.0,
    val width: Double = 1.0,
    val length: Double = 1.0,
    val tilt: Double = 1.0,
) {
    companion object {
        val Off = BotAvatarWhirl()
        val On = BotAvatarWhirl(strength = 1.0)
    }
}
