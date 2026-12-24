"""Draws the pictures of the README into docs/assets.

Usage (from the repository root): python docs/assets/make_images.py
  banner.svg                          the animated picture at the top
  preview.svg                         the picture for link previews (GitHub needs it as a PNG file)
  repair-light.svg, repair-dark.svg   the result chart of the first design
  shrink-light.svg, shrink-dark.svg   the life of a cached answer in the shrink design
  small-light.svg, small-dark.svg     the result chart of small entries only

The charts read their numbers from runs/m2/decision-report/decision.md and runs/m2/d14-report/decision.md, so they
always show the saved runs.
Needs the Python package fontTools and the font Bahnschrift, which is part of Windows. Letters are stored as shapes,
so the pictures look the same on every computer.
"""
import math
import os
import re
from xml.sax.saxutils import escape

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.ttLib import TTFont

HERE = os.path.dirname(os.path.abspath(__file__))
REPORTS = os.path.join(HERE, "..", "..", "runs", "m2")
FONT = TTFont(os.environ.get("README_FONT", "C:/Windows/Fonts/bahnschrift.ttf"))
CMAP, UPEM = FONT.getBestCmap(), FONT["head"].unitsPerEm

NAVY, WHITE, SOFT, QUIET = "#12233f", "#f5f8fc", "#b9c8dc", "#7f93ae"
TEXT, VECTOR, CHANGED = "#4a9cf0", "#00b093", "#e76624"  # checked for contrast and colour blindness on NAVY


class Drawing:
    """Collects SVG elements. Each letter shape is stored once and reused."""

    def __init__(self, width, height, title, style=""):
        self.width, self.height, self.title, self.style = width, height, title, style
        self.shapes, self.body = {}, []

    def add(self, element):
        self.body.append(element)

    def text(self, words, x, y, size, fill, weight=400, stretch=100, anchor="start", cls=""):
        glyphs = FONT.getGlyphSet(location={"wght": weight, "wdth": stretch})
        uses, at = [], 0
        for char in words:
            name = CMAP[ord(char)]
            key = (name, weight, stretch)
            if key not in self.shapes:
                pen = SVGPathPen(glyphs, ntos=lambda v: str(round(v)))
                glyphs[name].draw(pen)
                self.shapes[key] = (f"g{len(self.shapes)}", pen.getCommands())
            if self.shapes[key][1]:
                uses.append(f'<use href="#{self.shapes[key][0]}" x="{round(at)}"/>')
            at += glyphs[name].width
        scale = size / UPEM
        x -= {"start": 0, "middle": 0.5, "end": 1}[anchor] * at * scale
        extra = f' class="{cls}"' if cls else ""
        self.add(f'<g{extra} fill="{fill}"><g transform="translate({x:.1f} {y:.1f}) scale({scale:.5f} {-scale:.5f})">'
                 + "".join(uses) + "</g></g>")
        return at * scale

    def save(self, name):
        shapes = "".join(f'<path id="{i}" d="{d}"/>' for i, d in self.shapes.values() if d)
        style = f"<style>{self.style}</style>" if self.style else ""
        with open(os.path.join(HERE, name), "w", encoding="utf-8", newline="\n") as f:
            f.write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {self.width} {self.height}" '
                    f'width="{self.width}" height="{self.height}" role="img"><title>{escape(self.title)}</title>{style}'
                    f"<defs>{shapes}</defs>\n" + "\n".join(self.body) + "\n</svg>\n")


def background(d, colour):
    """The colour of the page, so it is not seen. If the theme changes while the page is open, the old picture stays
    until the page is loaded again, and its text must stay readable."""
    d.add(f'<rect width="{d.width}" height="{d.height}" rx="6" fill="{colour}"/>')


def width_of(words, size, weight, stretch):
    glyphs = FONT.getGlyphSet(location={"wght": weight, "wdth": stretch})
    return sum(glyphs[CMAP[ord(c)]].width for c in words) * size / UPEM


# ------------------------------------------------------------------ the banner

ROW, CHIP, WIDE, GAP = 32, 22, 124, 52
SPARE_TOP = 6 * ROW + 22  # the spare entries start below the dashed line

# One loop: a product sells out and leaves all lists, the entries below it move up, then it comes back.
LOOP = "10s cubic-bezier(.45,0,.2,1) infinite"
MOTION = f"""
.up{{animation:up {LOOP}}}.over{{animation:over {LOOP}}}.solid{{opacity:0;animation:solid {LOOP}}}
.tag{{animation:tag {LOOP}}}.out{{opacity:0;animation:out {LOOP}}}.back{{opacity:0;animation:back {LOOP}}}
.new{{opacity:0;animation:new {LOOP}}}
@keyframes up{{0%,31%{{transform:translateY(0)}}38%,68%{{transform:translateY(-{ROW}px)}}75%,100%{{transform:translateY(0)}}}}
@keyframes over{{0%,31%{{transform:translateY(0)}}38%,68%{{transform:translateY(-{SPARE_TOP - 5 * ROW}px)}}75%,100%{{transform:translateY(0)}}}}
@keyframes solid{{0%,32%{{opacity:0}}38%,68%{{opacity:1}}74%,100%{{opacity:0}}}}
@keyframes tag{{0%,26%{{opacity:1;transform:translateX(0)}}32%,73%{{opacity:0;transform:translateX(26px)}}79%,100%{{opacity:1;transform:translateX(0)}}}}
@keyframes out{{0%,12%{{opacity:0}}15%,32%{{opacity:1}}33%,100%{{opacity:0}}}}
@keyframes back{{0%,72%{{opacity:0}}76%,92%{{opacity:1}}96%,100%{{opacity:0}}}}
@keyframes new{{0%,31%{{opacity:0;transform:translateY({ROW}px)}}38%,68%{{opacity:1;transform:translateY(0)}}75%,100%{{opacity:0;transform:translateY({ROW}px)}}}}
@media (prefers-reduced-motion:reduce){{*{{animation:none!important}}}}
""".replace("\n", "")

# The products in their order, "*" is the one that sells out. The last two of each list are spare entries. The answer
# is what RRF gives for the first six of both lists: before the change A B * C D H, after it A B C D H E.
TEXT_LIST, VECTOR_LIST = "A*BCDEFG", "BAC*HDIE"
ANSWER, NEXT = "AB*CDH", "E"


def rrf_parts(product):
    text = TEXT_LIST.index(product) + 1 if product in TEXT_LIST[:6] else 0
    vector = VECTOR_LIST.index(product) + 1 if product in VECTOR_LIST[:6] else 0
    return [1 / (60 + p) if p else 0 for p in (text, vector)]


def chip(d, x, y, width, fill, letter=""):
    d.add(f'<rect x="{x:.1f}" y="{y}" width="{width:.1f}" height="{CHIP}" rx="4" fill="{fill}"/>')
    if letter:
        d.text(letter, x + 9, y + 16.5, 15, NAVY, 600)


def tag(d, x, y, words):
    """A price tag: pointed at the left, with a hole. It marks the product that changes."""
    d.add(f'<g class="tag"><path d="M{x} {y + 11}l10 -11h{WIDE - 14}a4 4 0 0 1 4 4v14a4 4 0 0 1 -4 4h-{WIDE - 14}z" '
          f'fill="{CHANGED}"/><circle cx="{x + 12}" cy="{y + 11}" r="2.8" fill="{NAVY}"/>')
    for cls, label in words:
        d.text(label, x + 24, y + 16.3, 15, NAVY, 700, cls=cls)
    d.add("</g>")


def ranked_list(d, x, top, order, fill, words, moving):
    change = order.index("*")
    for i, product in enumerate(order):
        spare = i >= 6
        y = top + (SPARE_TOP + (i - 6) * ROW if spare else i * ROW)
        if product == "*":
            tag(d, x, y, words)
            continue
        d.add(f'<g class="{"over" if i == 6 else "up"}">' if i > change else "<g>")
        if spare:
            d.add(f'<rect x="{x + 1}" y="{y + 1}" width="{WIDE - 2}" height="{CHIP - 2}" rx="3" fill="{fill}" '
                  f'fill-opacity=".22" stroke="{fill}" stroke-opacity=".75" stroke-width="1.5"/>')
            d.text(product, x + 9, y + 16.5, 15, SOFT, 600)
        if not spare or (i == 6 and moving):
            d.add('<g class="solid">' if spare else "<g>")
            chip(d, x, y, WIDE, fill, product)
            d.add("</g>")
        d.add("</g>")


def answer_chip(d, x, y, product):
    text, vector = (part * WIDE / (1 / 61 + 1 / 62) for part in rrf_parts(product))
    if text and vector:
        chip(d, x, y, text - 1, TEXT, product)
        chip(d, x + text + 1, y, vector - 1, VECTOR)
    else:
        chip(d, x, y, text or vector, TEXT if text else VECTOR, product)


def lists(d, x, top, words, moving):
    """Text list + vector list = answer. A still picture leaves out what appears only during the animation."""
    columns = [x, x + WIDE + GAP, x + 2 * (WIDE + GAP)]
    for at, name in zip(columns, ("Text", "Vectors", "Answer")):
        d.text(name, at, top - 16, 23, WHITE, 600)
    ranked_list(d, columns[0], top, TEXT_LIST, TEXT, words, moving)
    ranked_list(d, columns[1], top, VECTOR_LIST, VECTOR, words, moving)
    change = ANSWER.index("*")
    for i, product in enumerate(ANSWER):
        if product == "*":
            tag(d, columns[2], top + i * ROW, words)
            continue
        d.add('<g class="up">' if i > change else "<g>")
        answer_chip(d, columns[2], top + i * ROW, product)
        d.add("</g>")
    if moving:
        d.add('<g class="new">')
        answer_chip(d, columns[2], top + 5 * ROW, NEXT)
        d.add("</g>")
    middle = top + 3 * ROW + 8
    d.text("+", columns[1] - GAP / 2, middle, 38, QUIET, 400, anchor="middle")
    d.text("=", columns[2] - GAP / 2, middle, 38, QUIET, 400, anchor="middle")
    line = top + 6 * ROW + 5
    d.add(f'<path d="M{x} {line}H{columns[1] + WIDE}" stroke="{QUIET}" stroke-width="1.5" stroke-dasharray="6 5"/>')
    d.text("spare entries", columns[2], top + SPARE_TOP + 17, 19, SOFT, 400)
    d.text("below the line", columns[2], top + SPARE_TOP + 41, 19, SOFT, 400)


TITLE = ("hybrid-search-cache. A text list and a vector list add up to one answer. A product sells out and leaves all "
         "three lists, and spare entries move up.")


def banner():
    d = Drawing(1280, 400, TITLE, MOTION)
    d.add(f'<rect width="1280" height="400" rx="16" fill="{NAVY}"/>')
    name = "hybrid-search-cache"
    size = 584 / width_of(name, 1, 600, 78)
    d.text(name, 62, 190, size, WHITE, 600, 78)
    d.text("Products sell out and prices change.", 64, 247, 31, SOFT, 350, 92)
    d.text("The cached answer stays right.", 64, 289, 31, SOFT, 350, 92)
    lists(d, 740, 92, (("out", "sold out"), ("back", "in stock")), True)
    d.save("banner.svg")


def preview():
    d = Drawing(1280, 640, TITLE)
    d.add(f'<rect width="1280" height="640" fill="{NAVY}"/>')
    name = "hybrid-search-cache"
    d.text(name, 78, 176, 1120 / width_of(name, 1, 600, 85), WHITE, 600, 85)
    for i, line in enumerate(("Products sell out", "and prices change.", "The cached answer", "stays right.")):
        d.text(line, 84, 306 + i * 58 + (14 if i > 1 else 0), 46, SOFT, 350, 92)
    d.add('<g transform="translate(646 288) scale(1.16)">')
    lists(d, 0, 0, (("", "sold out"),), False)
    d.add("</g>")
    d.save("preview.svg")


# ------------------------------------------------------------------ the two themes of GitHub

THEMES = {"light": dict(ink="#1f2328", quiet="#59636e", grid="#d1d9e0", mark="#257de0", win="#00b894", tint=.18, page="#ffffff", box=.07),
          "dark": dict(ink="#f0f6fc", quiet="#9198a1", grid="#3d444d", mark="#338ced", win="#00a888", tint=.26, page="#0d1117", box=.12)}


# ------------------------------------------------------------------ the life of an answer

def life(theme):
    """New query, full entry, small entry, deleted. The small pictures use the bars of the banner."""
    c = THEMES[theme]
    d = Drawing(1000, 330, "The life of an answer in the shrink design. A new query costs 2 searches and is stored as a full "
                           "entry of 5,280 bytes: both lists with spare entries. When a product changes, its lists are "
                           "corrected. When memory is full, it becomes a small entry of 1,760 bytes: only the answer. A small "
                           "entry is deleted when a change could alter its answer.")
    background(d, c["page"])
    box, top, high = 236, 74, 158  # the full entry; the small one is drawn smaller, but not to scale
    full, small, small_box, small_high = 176, 584, 186, 112

    def bars(x, y, width, count, colours, faded=0):
        for i in range(count + faded):
            at = x
            for colour in colours:
                part = (width - 2 * (len(colours) - 1)) / len(colours)
                if i < count:
                    d.add(f'<rect x="{at:.1f}" y="{y + i * 17 + (7 if i >= count else 0)}" width="{part:.1f}" height="11" rx="2.5" fill="{colour}"/>')
                else:
                    d.add(f'<rect x="{at + .75:.1f}" y="{y + i * 17 + 7.75}" width="{part - 1.5:.1f}" height="9.5" rx="2" fill="{colour}" '
                          f'fill-opacity=".2" stroke="{colour}" stroke-width="1.5"/>')
                at += part + 2

    def arrow(x1, x2, y, words):
        d.add(f'<path d="M{x1} {y}H{x2 - 9}" stroke="{c["quiet"]}" stroke-width="2.5"/>'
              f'<path d="M{x2} {y}l-12 -7v14z" fill="{c["quiet"]}"/>')
        for i, line in enumerate(words):
            d.text(line, (x1 + x2 - 6) / 2, y - 12 - 22 * (len(words) - 1 - i), 18, c["quiet"], 400, 92, anchor="middle")

    def entry(x, y, width, height, colour, name, content, size):
        d.add(f'<rect x="{x + 1.5}" y="{y + 1.5}" width="{width - 3}" height="{height - 3}" rx="10" fill="{colour}" '
              f'fill-opacity="{c["box"]}" stroke="{colour}" stroke-width="3"/>')
        d.text(name, x + 18, y + 33, 23, c["ink"], 600)
        d.text(content, x + width / 2, top + high + 30, 18, c["ink"], 400, 95, anchor="middle")
        d.text(size, x + width / 2, top + high + 55, 18, c["quiet"], 400, 95, anchor="middle")

    middle = top + high / 2 + 8
    d.text("New query", 0, middle - 4, 23, c["ink"], 600)
    d.text("2 searches", 0, middle + 22, 18, c["quiet"], 400, 95)
    arrow(118, full - 4, middle, ())
    entry(full, top, box, high, TEXT, "Full entry", "both lists, spare entries", "5,280 bytes")
    bars(full + 18, top + 50, 94, 3, [TEXT], 2)
    bars(full + 124, top + 50, 94, 3, [VECTOR], 2)
    # the loop above the full entry
    a, b = full + 74, full + box - 74
    d.add(f'<path d="M{b} {top - 4}V{top - 20}a10 10 0 0 0 -10 -10H{a + 10}a10 10 0 0 0 -10 10V{top - 13}" fill="none" stroke="{c["quiet"]}" stroke-width="2.5"/>'
          f'<path d="M{a} {top - 3}l-7 -12h14z" fill="{c["quiet"]}"/>')
    d.text("a product changes: lists are corrected", full + box / 2, top - 43, 18, c["quiet"], 400, 92, anchor="middle")
    arrow(full + box + 6, small - 4, middle, ("memory", "is full"))
    small_top = middle - small_high / 2
    entry(small, small_top, small_box, small_high, VECTOR, "Small entry", "only the answer", "1,760 bytes")
    bars(small + 18, small_top + 48, small_box - 36, 3, [TEXT, VECTOR])
    arrow(small + small_box + 6, 908, middle, ("a change", "could alter", "the answer"))
    d.add(f'<path d="M914 {middle}l12 -21h70a4 4 0 0 1 4 4v34a4 4 0 0 1 -4 4h-70z" fill="{CHANGED}"/><circle cx="927" cy="{middle}" r="3.2" fill="{c["page"]}"/>')
    d.text("Deleted", 936, middle + 6.5, 17.5, NAVY, 700, 88)
    d.save(f"shrink-{theme}.svg")


# ------------------------------------------------------------------ the result charts

# Columns of the first table in each report. The range of the axis starts at `low` and spans `octaves` doublings.
REPAIR = dict(file="repair", report="decision-report", name="repair", searches="Repair", wins="Wins",
              low=.5, octaves=4, ticks=(.5, 1, 2, 4, 8))
SMALL = dict(file="small", report="d14-report", name="small entries only", searches="Small only", wins="Wins",
             low=.125, octaves=4.5, ticks=(.125, .25, .5, 1, 2))


def ratios(design=REPAIR):
    """(products, skew, rate, mix) -> searches of the design divided by those of the best simple cache."""
    out, header = {}, None
    with open(os.path.join(REPORTS, design["report"], "decision.md"), encoding="utf-8") as f:
        for line in f:
            fields = [field.strip() for field in line.strip().strip("|").split("|")]
            if fields[0] == "Cell" and "Strategy" not in fields:
                header = fields
            cell = re.fullmatch(r"n=(\d+) a=([\d.]+) rate=(\d+) (\w+)", fields[0])
            if not cell or len(fields) != len(header):
                continue
            at = header.index(design["searches"])
            simple = min(int(fields[header.index("Best qualifying TTL") + 1]), int(fields[header.index("Delete-affected")]))
            ratio = int(fields[at]) / simple
            assert (ratio <= .7) == (fields[header.index(design["wins"], at)] == "yes"), line
            out[int(cell.group(1)), cell.group(2), int(cell.group(3)), cell.group(4)] = ratio
    assert len(out) == 16
    return out


def chart(theme, design):
    c, data = THEMES[theme], ratios(design)
    left, right, top, step = 372, 968, 96, 37
    wins = sum(r <= .7 for r in data.values())
    name = design["name"]
    d = Drawing(1000, 540, f"Searches of {name} compared with the best simple cache in 16 traffic settings. {name.capitalize()} wins at "
                           f"0.7 times or less. It wins {wins} of 16. The worst value is {max(data.values()):.1f} times.")
    background(d, c["page"])
    x = lambda ratio: left + math.log2(ratio / design["low"]) / design["octaves"] * (right - left)
    bottom = top + 2 * 34 + 8 * step + 10
    d.add(f'<rect x="{left}" y="{top - 6}" width="{x(.7) - left:.1f}" height="{bottom - top + 6}" fill="{c["win"]}" fill-opacity="{c["tint"]}"/>')
    for tick in design["ticks"]:
        d.add(f'<path d="M{x(tick):.1f} {top - 6}V{bottom}" stroke="{c["quiet"] if tick == 1 else c["grid"]}" stroke-width="{1.5 if tick == 1 else 1}"/>')
        d.text(f"{tick:g}×", x(tick), bottom + 26, 19, c["quiet"], anchor="middle")
    d.add(f'<path d="M{x(.7):.1f} {top - 6}V{bottom}" stroke="{c["quiet"]}" stroke-width="1.5" stroke-dasharray="6 4"/>')
    d.text("wins", (left + x(.7)) / 2, top - 16, 19, c["ink"], 600, anchor="middle")
    d.text("same number of searches", x(1) + 2, top - 16, 19, c["quiet"])
    # legend
    d.add(f'<circle cx="9" cy="22" r="7" fill="none" stroke="{c["mark"]}" stroke-width="3"/>')
    at = 26 + d.text("10,000 products", 26, 29, 20, c["ink"]) + 34
    d.add(f'<circle cx="{at}" cy="22" r="8.5" fill="{c["mark"]}"/>')
    d.text("100,000 products", at + 17, 29, 20, c["ink"])
    y = top + 14
    for skew, group in (("0.9", "Demand is spread out"), ("1.2", "A few queries dominate")):
        d.text(group, 0, y + 7, 21, c["ink"], 600)
        y += 34
        for rate in (1, 10):
            for mix, words in (("BALANCED", "balanced"), ("PRICE_HEAVY", "mostly prices")):
                small, large = data[10000, skew, rate, mix], data[100000, skew, rate, mix]
                d.text(f"{rate} change{'s' if rate > 1 else ''} per 1,000 reads, {words}", 0, y + 7, 19, c["quiet"], 400, 90)
                d.add(f'<path d="M{x(small):.1f} {y}H{x(large):.1f}" stroke="{c["grid"]}" stroke-width="3"/>')
                d.add(f'<circle cx="{x(small):.1f}" cy="{y}" r="7" fill="{c["page"]}" stroke="{c["mark"]}" stroke-width="3"/>')
                d.add(f'<circle cx="{x(large):.1f}" cy="{y}" r="8.5" fill="{c["mark"]}"/>')
                if small == min(data.values()):
                    d.text(f"{small:.2f}×", x(small) - 15, y + 7, 19, c["ink"], 600, anchor="end")
                if small == max(data.values()):
                    d.text(f"{small:.1f}×", x(small) + 15, y + 7, 19, c["ink"], 600)
                if large == max(data.values()) and mix == "BALANCED":
                    d.text(f"{large:.1f}×", x(large), y - 15, 19, c["ink"], 600, anchor="middle")
                y += step
    d.text(f"Searches that {name} need{'s' if design is REPAIR else ''}, compared with the best simple cache", (left + right) / 2, bottom + 58, 19, c["quiet"], anchor="middle")
    d.save(f"{design['file']}-{theme}.svg")


if __name__ == "__main__":
    banner()
    preview()
    for t in THEMES:
        chart(t, REPAIR)
        chart(t, SMALL)
        life(t)
    print("drawn:", ", ".join(sorted(f for f in os.listdir(HERE) if f.endswith(".svg"))))
