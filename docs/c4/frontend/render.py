"""Render the three M2-58 C4 views with Python 3.9+ (standard library only)."""
from html import escape
from pathlib import Path

ROOT = Path(__file__).resolve().parent
BASE = "7c7a3b1"
# Milestone 1 palette. Each pair is a fill and its outline.
PALETTE = {
    "person": ("#305548", "#254437"), "spa": ("#dfeccf", "#79a14f"),
    "container": ("#eef4e7", "#94b477"), "external": ("#ecefed", "#acbbb2"),
    "component": ("#edf2fc", "#95afe3"), "headless": ("#f8f2e6", "#d5b36e"),
    "shared": ("#f1eef8", "#c0afe4"), "planned": ("#fffdf6", "#b78129"),
}
LINES = {"call": "#728879", "live": "#68519a", "callback": "#f08400", "change": "#9070df",
         "planned": "#996d22"}


def text(x, y, value, size=15, weight=400, color="#465b50", anchor="middle"):
    return (f'<text x="{x}" y="{y}" font-size="{size}" font-weight="{weight}" '
            f'fill="{color}" text-anchor="{anchor}">{escape(value)}</text>')


def rounded(points):
    """Round elbows without changing the direction at either endpoint."""
    def toward(a, b):
        dx, dy = b[0] - a[0], b[1] - a[1]
        length = abs(dx) + abs(dy)
        r = min(10, length // 2)
        return f"{a[0]+dx*r//length},{a[1]+dy*r//length}"

    path = f"M{points[0][0]},{points[0][1]}"
    for a, b, c in zip(points, points[1:], points[2:]):
        path += f" L{toward(b, a)} Q{b[0]},{b[1]} {toward(b, c)}"
    return path + f" L{points[-1][0]},{points[-1][1]}"


class View:
    def __init__(self, level, title, summary, width, height):
        self.boxes = {}
        title = "RoomScanner Customer Portal - Frontend " + title
        self.parts = [
            f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 {width} {height}" '
            f'width="{width}" height="{height}" font-family="Helvetica, Arial, sans-serif" '
            'role="img" aria-labelledby="title desc">',
            f'<title id="title">{escape(title)}</title><desc id="desc">{escape(summary)}</desc>',
            '<defs>',
        ]
        for key, color in LINES.items():
            self.parts.append(
                f'<marker id="arrow-{key}" markerWidth="14" markerHeight="14" markerUnits="userSpaceOnUse" '
                'refX="12" refY="7" orient="auto-start-reverse">'
                f'<path d="M2 2L12 7L2 12" fill="none" stroke="{color}" '
                f'stroke-width="{1.2 if key == "call" else 2}"/></marker>')
        self.parts += [
            '</defs><rect width="100%" height="100%" fill="white"/>',
            text(18, 36, title, 24, 700, "#1c3029", "start"),
            text(18, 65, f"C4 Level {level} · {summary}", 17, 400, "#65499a", "start"),
            text(width-20, 64, f"M2-58  ·  {BASE}", 14, 400, "#526658", "end"),
        ]

    def group(self, x, y, w, h, title, subtitle, kind="system"):
        fill, border, ink = {
            "system": ("#fafbf6", "#b3c9a0", "#456a4f"),
            "module": ("#f8faf2", "#b3c9a0", "#456a4f"),
            "headless": ("#fbf8ef", "#e5cc94", "#926c27"),
            "shared": ("#f7f5fb", "#c8b8e8", "#68519a"),
        }[kind]
        self.parts += [
            f'<rect x="{x}" y="{y}" width="{w}" height="{h}" fill="{fill}" '
            f'stroke="{border}" stroke-width="1.3" stroke-dasharray="7 5"/>',
            text(x+16, y+26, title.upper(), 15, 700, ink, "start"),
            text(x+16, y+46, subtitle, 13, 400, ink, "start"),
        ]

    def node(self, key, x, y, w, h, title, role, *lines, kind="component"):
        if key in self.boxes:
            raise ValueError(key)
        self.boxes[key] = x, y, w, h
        fill, border = PALETTE[kind]
        mid = x + w // 2
        top = y + (h - 20 * len(lines)) // 2 - 4
        title_ink, ink = ("white", "white") if kind == "person" else ("#1f372d", "#4f6257")
        radius = 38 if kind == "person" else 4
        dash = ' stroke-dasharray="7 4"' if kind == "planned" else ""
        self.parts += [
            f'<g id="{key}" class="node"><title>{escape(title)}</title>',
            f'<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="{radius}" '
            f'fill="{fill}" stroke="{border}" stroke-width="1.2"{dash}/>',
            text(mid, top, title, 18, 700, title_ink),
            text(mid, top+20, f"[{role}]", 14, 400, ink),
            *(text(mid, top+41+i*20, line, 15, 400, ink) for i, line in enumerate(lines)),
            '</g>',
        ]

    def note(self, x, y, w, title, *lines, live=False):
        fill, border, ink = ("#f4f0fb", "#b69be6", "#372b57") if live else ("#fffdf6", "#e5cc94", "#795c27")
        self.parts += [
            f'<rect x="{x}" y="{y}" width="{w}" height="{53+20*len(lines)}" rx="4" '
            f'fill="{fill}" stroke="{border}"/>',
            text(x+14, y+25, title, 15, 700, ink, "start"),
            *(text(x+14, y+47+20*i, line, 14, 400, "#433e35", "start") for i, line in enumerate(lines)),
        ]

    def edge(self, source, target, label, points, caption, style="call", both=False):
        for key, (px, py) in [(source, points[0]), (target, points[-1])]:
            x, y, w, h = self.boxes[key]
            if not ((px in (x, x+w) and y <= py <= y+h) or (py in (y, y+h) and x <= px <= x+w)):
                raise ValueError((key, px, py))
        start = f' marker-start="url(#arrow-{style})"' if both else ""
        dash = {"callback": ' stroke-dasharray="11 7"', "change": ' stroke-dasharray="2 7"',
                "planned": ' stroke-dasharray="6 5"'}.get(style, "")
        ink = {"live": "#432f79", "change": "#6048a3", "planned": "#795c27"}.get(style, "#41594a")
        lines = label.split("|")
        cx, cy = caption
        self.parts += [
            f'<g class="edge"><title>{source} {"↔" if both else "→"} {target} · {escape(label)}</title>',
            f'<path d="{rounded(points)}" fill="none" stroke="{LINES[style]}" '
            f'stroke-width="{1.2 if style == "call" else 2}" marker-end="url(#arrow-{style})"{start}{dash}/>',
            '<g stroke="white" stroke-width="5" stroke-linejoin="round" paint-order="stroke">',
            *(text(cx, cy+5+16*i-8*(len(lines)-1), line, 14, 400, ink) for i, line in enumerate(lines)),
            '</g></g>',
        ]

    def down(self, source, target, label, x, style="call", both=False):
        _, y, _, height = self.boxes[source]
        a, b = y + height, self.boxes[target][1]
        self.edge(source, target, label, [(x, a), (x, b)], (x, (a+b)//2), style, both)

    def save(self, filename):
        path = ROOT / (filename + ".svg")
        path.write_bytes(("\n".join(self.parts) + "\n</svg>\n").encode("utf-8"))


# FE-1. The amber pair is a plan, separate from the running Squad 7 routes.
v = View(2, "Container Diagram", "React SPA, API Gateway and the systems the browser talks to", 1840, 1380)
v.group(14, 240, 1412, 1108, "Customer Portal (CP)", "Software system boundary")
v.node("user", 582, 96, 316, 108, "Customer / Guest / Admin", "Person", "Uses the portal in a browser", kind="person")
v.node("spa", 450, 310, 580, 176, "Frontend SPA", "Container · React + TypeScript · Browser",
       "Account, search, booking, reviews, membership and events",
       "Feature UI → hooks → services → shared HTTP client",
       "SessionProvider keeps the access JWE in memory.",
       "Headless controls supply input behaviour and accessibility.", kind="spa")
v.down("user", "spa", "Uses the portal|[Browser]", 740)
v.note(38, 312, 365, "Live booking updates",
       "STOMP CONNECT uses the current access JWE.",
       "A push on /user/queue/booking-updates or",
       "a reconnect triggers fresh HTTP reads.",
       "Payment sends a 303 to /payments/:paymentId.",
       "HTTP-29 checks booking or Premium status.", live=True)
v.node("session", 46, 547, 350, 112, "Session store", "Browser · sessionStorage",
       "Refresh token, one-time OAuth state", "and separate idempotency keys", kind="container")
v.edge("spa", "session", "Reads / writes", [(486, 486), (486, 603), (396, 603)], (486, 554))
v.node("web", 544, 584, 392, 106, "Frontend web server", "Container · Nginx · Machine 3",
       "Serves the bundle and proxies API traffic", kind="container")
v.down("spa", "web", "Loads SPA and calls /api/|[HTTP, JSON]", 642)
v.down("spa", "web", "Live updates on /ws|[WebSocket, STOMP]", 844, "live", True)
v.node("gateway", 294, 786, 838, 108, "API Gateway", "Container · Spring Cloud Gateway",
       "Validates protected calls and routes requests via Eureka. Payment callbacks go to Payment.", kind="container")
v.down("web", "gateway", "Forwards REST calls", 642)
v.down("web", "gateway", "Upgrades /ws", 844, "live", True)
for key, y, title, role, info in [
    ("cdn", 434, "Cloudinary", "External system", "Signed avatar uploads and image delivery"),
    ("paypal", 666, "PayPal Checkout", "External system · Sandbox", "Hosted checkout and payment verification"),
    ("pp", 1080, "Provider Portal", "Partner system · Squad 7", "Rooms, outcomes and rating queries"),
]:
    v.node(key, 1510, y, 310, 112, title, role, info, kind="external")
v.node("google", 46, 96, 310, 108, "Google Sign-In", "External system",
       "Optional sign-in and browser callback", kind="external")
v.edge("spa", "google", "Google sign-in and return|[HTTPS, browser]",
       [(450, 341), (426, 341), (426, 150), (356, 150)], (465, 212), both=True)
v.node("identity", 46, 786, 200, 108, "Identity", "Container · Spring Boot",
       "Auth and profile", "Avatar signatures", kind="container")
v.edge("gateway", "identity", "REST", [(294, 840), (246, 840)], (270, 840))
v.edge("identity", "google", "Exchanges code and verifies|ID token [HTTPS]",
       [(196, 786), (196, 722), (26, 722), (26, 150), (46, 150)], (128, 722))
v.edge("spa", "cdn", "Uploads and displays avatars|[HTTPS]", [(1030, 396), (1510, 490)], (1264, 442), both=True)
v.edge("spa", "paypal", "Opens hosted checkout|[HTTPS, browser]", [(1030, 452), (1510, 695)], (1264, 570))
v.edge("paypal", "web", "Return via Nginx|[HTTPS, browser]",
       [(1510, 720), (1250, 720), (1250, 652), (936, 652)], (1090, 652), "callback")
v.edge("paypal", "gateway", "Webhook|[HTTPS, server]", [(1510, 750), (1230, 750), (1230, 834), (1132, 834)],
       (1340, 750), "callback")
for i, (key, title, path, detail) in enumerate([
    ("notify", "Notification", "Booking updates", "STOMP over /ws"),
    ("search", "Search & Catalogue", "Providers and rooms", "HTTP-15–17"),
    ("booking", "Booking", "Quotes and orders", "HTTP-18–22, 31"),
    ("rating", "Rating", "Reviews and presets", "HTTP-23–27"),
    ("membership", "Membership & Event", "Premium and events", "HTTP-09–13"),
    ("payment", "Payment", "Options, status, retry", "HTTP-28–30"),
]):
    x = 36 + 230*i
    v.node(key, x, 994, 214, 112, title, "Container · Spring Boot", path, detail, kind="container")
    if key in ("notify", "payment"):
        port = 340 if key == "notify" else 1100
        v.edge("gateway", key, "Relays /ws" if i == 0 else "REST + callbacks",
               [(port, 894), (port, 940), (x+107, 940), (x+107, 994)], ((port+x+107)//2, 940),
               "live" if i == 0 else "call", i == 0)
    else:
        v.down("gateway", key, "REST", x+107)
v.edge("payment", "paypal", "Create, capture, query|[HTTPS]", [(1400, 1048), (1468, 1048), (1468, 766), (1510, 766)],
       (1468, 904))
v.node("kafka", 266, 1200, 838, 108, "Squad messaging", "Kafka · Machine 4",
       "Search PP-01–03, booking requests and outcomes, ratings CP-02/03 and membership CP-04", kind="shared")
for key, x, label in [("search", 373, "Catalogue"), ("booking", 603, "Bookings"), ("rating", 833, "Ratings"),
                      ("membership", 1063, "CP-04")]:
    v.down(key, "kafka", label, x, both=True)
v.edge("kafka", "pp", "Requests, replies and outcomes|[Kafka]", [(1104, 1254), (1118, 1254), (1118, 1152), (1510, 1152)],
       (1330, 1152), both=True)
v.node("adapters", 1132, 1200, 268, 108, "Shared PMS adapters", "Planned · #61, #67, #73",
       "Search, Booking and Rating", kind="planned")
v.node("pms", 1510, 1232, 310, 108, "Shared PMS", "Planned · Machine 5",
       "Cross-squad room exchange", kind="planned")
v.edge("adapters", "pms", "rs.pms.*|[Kafka]", [(1400, 1270), (1510, 1270)], (1455, 1270), "planned", True)
v.save("containers")

# FE-2. Reads, writes and the review picker have distinct service paths.
v = View(3, "Component Diagram: Reviews module",
         "Business-domain components and the headless controls they use", 1740, 1500)
v.group(14, 96, 1712, 1376, "Customer Portal (CP)", "Software system boundary")
v.group(36, 168, 1668, 1016, "Frontend", "Container · React + Vite · Customer browser", "module")
v.group(356, 240, 924, 685, "Review flow", "Reviews module and Booking client", "module")
v.group(1320, 240, 360, 685, "Headless components", "src/headless", "headless")
v.group(356, 950, 924, 206, "Shared", "src/shared and src/state/session", "shared")
v.node("pages", 58, 322, 241, 150, "Pages", "React Router",
       "/reviews/new", "/reviews/me", "/providers/:providerId/reviews", kind="container")
v.node("write", 386, 326, 254, 130, "WriteReview", "React UI",
       "Filters eligible stays and", "opens the form for one stay")
v.node("mine", 690, 326, 254, 130, "MyReviewsList", "React UI",
       "Filters loaded reviews, edits", "and confirms archive")
v.node("public", 994, 326, 254, 130, "ProviderReviews", "React UI",
       "Displays public reviews", "without owner actions")
v.edge("pages", "write", "Renders", [(299, 392), (386, 392)], (342, 392))
for x, key, label in [(740, "mine", "My reviews"), (1040, "public", "Provider reviews")]:
    y = 312 if key == "mine" else 298
    v.edge("pages", key, label, [(250 if key == "mine" else 196, 322),
           (250 if key == "mine" else 196, y), (x, y), (x, 326)], (x-90, y))
v.node("form", 650, 534, 334, 128, "ReviewForm", "React UI",
       "Overall and three optional scores", "Presets, comment and save actions")
v.edge("write", "form", "Selected stay", [(562, 456), (562, 500), (700, 500), (700, 534)], (631, 500))
v.down("mine", "form", "Edit in place", 817)
v.node("stayHook", 384, 550, 226, 102, "useReviewStays", "React hook", "Follows list cursors")
v.down("write", "stayHook", "Loads stays", 466)
v.node("lists", 1020, 546, 236, 116, "List hooks", "React hooks",
       "useMyReviews", "useProviderReviews")
v.edge("public", "lists", "Public list", [(1150, 456), (1150, 546)], (1150, 515))
v.edge("mine", "lists", "Owner list", [(896, 456), (896, 500), (1064, 500), (1064, 546)], (980, 500))
v.node("bookings", 384, 760, 226, 120, "listBookings", "Booking API client",
       "GET /bookings", "Mixed groups and cursor")
v.down("stayHook", "bookings", "HTTP-20", 494)
v.node("hooks", 650, 760, 298, 120, "useReviewForm", "React hook",
       "Owns scores and validates input", "usePresets loads options")
v.down("form", "hooks", "Values and callbacks", 800)
v.node("service", 1040, 746, 216, 148, "reviewService", "TypeScript API client",
       "Reads lists and presets", "Creates, edits and", "archives reviews")
v.edge("lists", "service", "HTTP-23, 26, 27", [(1180, 662), (1180, 746)], (1180, 713))
v.edge("hooks", "service", "HTTP-24,|25, 27", [(948, 820), (1040, 820)], (994, 820))
v.node("card", 1352, 326, 296, 130, "ReviewCardUI", "React + useReviewCard",
       "Renders one overall score", "and expandable review text", kind="headless")
v.node("stars", 1352, 534, 296, 128, "RatingInputUI", "React + useRatingInput",
       "Editable form or read-only stars", "See FE-3 for the callback path", kind="headless")
v.node("controls", 1352, 750, 296, 136, "List controls", "React hooks",
       "useTextField and useSelect filter", "useButton handles list actions", kind="headless")
v.edge("public", "card", "Renders", [(1248, 396), (1352, 396)], (1300, 396))
v.edge("mine", "card", "Owner actions", [(852, 326), (852, 270), (1294, 270), (1294, 352), (1352, 352)], (1156, 270))
v.down("card", "stars", "Read-only score", 1500)
v.edge("form", "stars", "Four form controls", [(916, 662), (916, 680), (1294, 680), (1294, 596), (1352, 596)], (1044, 680))
v.edge("mine", "controls", "Filters and actions", [(932, 456), (932, 478), (1306, 478), (1306, 812), (1352, 812)], (1200, 478))
v.node("http", 386, 1020, 248, 106, "httpClient", "TypeScript · Fetch",
       "Unwraps the data envelope", kind="shared")
v.node("session", 748, 1020, 216, 106, "SessionProvider", "React context", "In-memory access JWE", kind="shared")
v.node("api", 1064, 1020, 190, 106, "API paths", "TypeScript", "Gateway routes", kind="shared")
v.down("bookings", "http", "GET", 555)
v.edge("bookings", "api", "Booking path", [(580, 880), (580, 986), (1098, 986), (1098, 1020)], (826, 986))
v.edge("service", "http", "GET, POST, PATCH, DELETE", [(1086, 894), (1086, 940), (604, 940), (604, 1020)], (826, 940))
v.down("service", "api", "Uses paths", 1160)
v.edge("session", "http", "Supplies|token reader", [(748, 1073), (634, 1073)], (691, 1073))
v.node("gateway", 386, 1272, 248, 112, "API Gateway", "Spring Cloud Gateway", "Routes by path", kind="container")
v.down("http", "gateway", "JSON via Nginx", 510)
v.node("booking", 58, 1272, 214, 112, "Booking", "Spring Boot", "Customer stay groups", kind="container")
v.node("rating", 796, 1272, 250, 112, "Rating", "Spring Boot", "Provider-sharded reviews", kind="container")
v.edge("gateway", "booking", "HTTP-20", [(386, 1328), (272, 1328)], (329, 1328))
v.edge("gateway", "rating", "HTTP-23–27", [(634, 1328), (796, 1328)], (715, 1328))
v.edge("booking", "rating", "Eligibility →    •    ← Creation and archive    [Kafka]",
       [(165, 1384), (165, 1430), (921, 1430), (921, 1384)], (543, 1430), both=True)
v.note(58, 548, 268, "WRITE FLOW",
       "1   Pick a NOT_REVIEWED stay.",
       "2   Check eligibility and the date.",
       "3   Send the PP booking ID as",
       "     sourceBookingId on HTTP-25.")
v.note(58, 742, 268, "EDIT AND ARCHIVE",
       "Edit reuses the selected review.",
       "PATCH sends all editable values.",
       "DELETE follows confirmation.",
       "The owner list removes the card.")
v.note(1320, 979, 360, "PRESETS",
       "HTTP-24 supplies options by category",
       "and score group. Choose at most two.",
       "Changing groups clears the selection.")
v.note(1120, 1250, 548, "REVIEW ELIGIBILITY",
       "Rating checks the booking snapshot before accepting a new review.",
       "Booking publishes eligibility changes on rs.cp.booking.events.",
       "Rating publishes creation and archive events on rs.cp.rating.events.",
       "Booking updates its local projection for the next HTTP-20 read.")
v.save("reviews")

v = View(3, "Component Diagram: RatingInput headless module",
         "One headless component used by Reviews and Search", 1490, 1190)
v.group(14, 100, 1462, 828, "Frontend", "Container · React + Vite · Customer browser")
v.group(34, 168, 370, 580, "Review form and cards", "src/modules/reviews and src/headless/review-card", "module")
v.group(1086, 168, 370, 580, "Search module", "src/modules/search", "module")
v.group(546, 312, 398, 416, "RatingInput module", "src/headless/rating-input · No service", "headless")
v.group(1086, 772, 370, 140, "Shared", "src/shared", "shared")
v.node("form", 74, 244, 290, 128, "ReviewForm", "React UI",
       "Overall is required. Service,", "friendliness and room are optional.")
v.node("card", 108, 442, 256, 104, "ReviewCardUI", "Headless · React",
       "Owner and public review lists", kind="headless")
v.node("formState", 74, 612, 290, 108, "useReviewForm", "React hook",
       "Owns overall and category scores")
v.node("ui", 584, 394, 322, 116, "RatingInputUI", "Headless UI · React",
       "Five radio buttons or read-only stars", "Caller supplies label and CSS classes", kind="headless")
v.node("hook", 584, 594, 322, 112, "useRatingInput", "Headless hook · React",
       "Hover preview and keyboard selection", "Only whole stars 1–5 can be selected", kind="headless")
v.node("rooms", 1126, 244, 290, 128, "ProviderRooms", "React UI · RoomViews.tsx",
       "Shows provider.overallRating", "or “No ratings yet” when absent")
v.node("listing", 1126, 442, 290, 104, "useProviderRooms", "React hook", "Loads the provider and room list")
v.node("catalogue", 1126, 612, 290, 108, "catalogueService", "TypeScript API client", "HTTP-16 · Provider rooms")
v.node("http", 1176, 812, 224, 84, "httpClient", "Fetch · Gateway via Nginx", kind="shared")
v.edge("form", "ui", "Form · value and|onChange(n)", [(364, 304), (484, 304), (484, 420), (584, 420)], (477, 352))
v.edge("card", "ui", "Card · read-only overall score", [(364, 480), (584, 480)], (474, 480))
v.edge("rooms", "ui", "Summary · read-only|provider average", [(1126, 304), (1010, 304), (1010, 450), (906, 450)], (1010, 363))
v.down("form", "formState", "Uses", 89)
v.down("ui", "hook", "Uses", 745)
v.edge("hook", "formState", "Changes the bound score|via onChange(n)", [(584, 658), (364, 658)], (474, 658), "change")
v.down("rooms", "listing", "Loads the listing", 1270)
v.down("listing", "catalogue", "Calls rooms()", 1270)
v.down("catalogue", "http", "GET", 1270)
v.note(34, 960, 419, "THREE USES",
       "Form · Overall and three category controls",
       "Card · Individual review from HTTP-23 or HTTP-26",
       "Summary · Provider aggregate from HTTP-16")
v.note(477, 960, 518, "DISPLAY AND ACCESSIBILITY",
       "Form uses a radiogroup with one tab stop and aria-checked.",
       "Card and summary use a labelled image with five star spans.",
       "Each star receives --fill so a fractional average stays visible.")
v.note(1019, 960, 437, "KEYBOARD AND POINTER",
       "Arrow keys step through values. Home selects 1.",
       "End selects 5. Hover previews until pointer exit.",
       "Read-only modes never call onChange.")
v.note(34, 1090, 1422, "FE-U01 · MODULE BOUNDARY",
       "The dotted arrow represents a supplied callback. The headless hook imports no feature code and makes no network requests. ReviewForm binds setOverall or rate(category, score).")
v.save("rating-input")
