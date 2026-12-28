package eva.hud

import gokotlin.GoEmbed
import gokotlin.embedded

/*
 * The HUD font, and the only one: Overpass Mono 4.000 (SIL Open Font License 1.1,
 * src/main/resources/fonts/OFL.txt), Regular and Bold, embedded in the binary with go:embed. Both the GPU
 * canvas (CanvasPainter) and the CPU layers (ImagePainter) draw with these two files; text is measured with
 * gg's advances of the same files (textWidth). It has no CJK glyphs: 警告 is vector art (Icons.kt).
 */

@GoEmbed("fonts/OverpassMono-Regular.ttf")
val hudFontRegular: ByteArray = embedded()

@GoEmbed("fonts/OverpassMono-Bold.ttf")
val hudFontBold: ByteArray = embedded()
