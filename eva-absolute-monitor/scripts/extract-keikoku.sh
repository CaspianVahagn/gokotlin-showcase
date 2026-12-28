#!/usr/bin/env bash
# Writes src/main/resources/icons/keikoku.svg: the outlines of 警告 (U+8B66, U+544A) from
# Source Han Mono Bold 1.002 (Adobe, SIL Open Font License 1.1), plus the font's licence next to it.
# The font and a fontTools venv live in a temporary directory that is removed afterwards.
# Needs python3 (venv) and curl. Run from anywhere: scripts/extract-keikoku.sh
set -euo pipefail

ROOT=$(cd "$(dirname "$0")/.." && pwd)
OUT=$ROOT/src/main/resources/icons
TAG=1.002
URL=https://raw.githubusercontent.com/adobe-fonts/source-han-mono/$TAG
FONT_SHA=7e4b4d99cd67c3bf0c6c8df7a27bec5cb4906932dc50612305e79aebea57fe56
FONTTOOLS=4.69.1

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
curl -sfL -o "$TMP/font.otf" "$URL/Bold/OTC/SourceHanMono-Bold.otf"
curl -sfL -o "$TMP/LICENSE.md" "$URL/LICENSE.md"
echo "$FONT_SHA  $TMP/font.otf" | sha256sum -c --quiet
python3 -m venv "$TMP/venv"
"$TMP/venv/bin/pip" install -q --disable-pip-version-check "fonttools==$FONTTOOLS"
mkdir -p "$OUT"
cp "$TMP/LICENSE.md" "$OUT/LICENSE-SourceHanMono.md"

"$TMP/venv/bin/python" -I - "$TMP/font.otf" "$OUT/keikoku.svg" <<'PY'
import sys
from fontTools.ttLib import TTFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen

font = TTFont(sys.argv[1])
glyphs = font.getGlyphSet()
cmap = font.getBestCmap()
os2 = font["OS/2"]
ascent = os2.sTypoAscender
height = os2.sTypoAscender - os2.sTypoDescender  # the em box, 1000 units
version = font["head"].fontRevision

def num(v):
    return str(int(v)) if v == int(v) else ("%.1f" % v)

x = 0
parts = []
ids = []
for ch in "警告":
    name = cmap[ord(ch)]
    pen = SVGPathPen(glyphs, ntos=num)
    # Font units are y-up from the baseline; SVG is y-down from the top of the em box.
    glyphs[name].draw(TransformPen(pen, (1, 0, 0, -1, x, ascent)))
    parts.append(pen.getCommands())
    ids.append("U+%04X glyph %d (%s)" % (ord(ch), font.getGlyphID(name), name))
    x += font["hmtx"][name][0]

with open(sys.argv[2], "w", encoding="utf-8") as f:
    f.write('<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 %d %d">\n' % (x, height))
    f.write("<!-- 警告 (keikoku, warning): %s from Source Han Mono Bold %.3f, (c) 2014-2019 Adobe, "
            "SIL Open Font License 1.1 (LICENSE-SourceHanMono.md). Written by scripts/extract-keikoku.sh. -->\n"
            % (", ".join(ids), version))
    f.write('<path d="%s"/>\n' % "".join(parts))
    f.write("</svg>\n")
PY
echo "wrote $OUT/keikoku.svg"
