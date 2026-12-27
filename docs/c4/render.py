"""Render the CP backend views. Requires Python 3 and Graphviz dot."""
from pathlib import Path
import subprocess
from html import escape

ROOT = Path(__file__).resolve().parent
COLORS = {"app": "#124978", "data": "#17655D", "ext": "#475569", "broker": "#753B65"}
def draw(name, title, nodes, edges):
    lines = ['digraph G {', 'graph [rankdir=TB bgcolor="white" pad=.25 nodesep=.32 ranksep=.56 '
             'fontname="Helvetica" fontcolor="#15304A" fontsize=21 labelloc=t labeljust=l '
             f'label="{title}   /   CP a1031f1\\n "]',
             'node [shape=box style="rounded,filled" fontname=Helvetica fontcolor=white margin=".18,.12"]',
             'edge [fontname=Helvetica fontsize=10 color="#71849B" fontcolor="#334155" arrowsize=.65]']
    for key, (label, text, kind) in nodes.items():
        lines.append(f'{key} [color="{COLORS[kind]}" label=<<B>{escape(label)}</B><BR/>'
                     f'<FONT POINT-SIZE="11">{escape(text)}</FONT>>]')
    for source, target, action in edges:
        assert source in nodes and target in nodes
        lines.append(f'{source} -> {target} [label="{action}"]')
    subprocess.run(["dot", "-Tsvg", "-o", str(ROOT / (name + ".svg"))],
                   input="\n".join(lines + ["}"]), text=True, check=True)

gateway = ("API Gateway", "Spring Cloud Gateway · 8080", "app")
broker = ("Kafka", "Partner topics and CP events", "broker")
paypal = ("PayPal", "Sandbox · Orders and Payments", "ext")
booking = ("Booking", "Spring Boot · 8005", "app")
payment = ("Payment", "Spring Boot · 8006", "app")
identity = ("Identity", "Spring Boot · 8001", "app")
draw("containers", "01   Customer Portal backend", {
    "web": ("Customer SPA", "React · Nginx", "ext"), "gw": gateway,
    "discovery": ("Discovery", "Eureka · 8761", "app"),
    "identity": identity, "booking": booking, "payment": payment,
    "search": ("Search catalogue", "Spring Boot · 8002", "app"),
    "rating": ("Rating", "Spring Boot · 8003", "app"),
    "member": ("Membership and events", "Spring Boot · 8004 · scaffold", "app"),
    "notify": ("Notification", "Spring Boot · 8007", "app"),
    "redis": ("Redis", "Rate limits, revocation, routing, rating", "data"),
    "db": ("PostgreSQL", "Service databases and regional shards", "data"),
    "bus": broker, "pp": ("Provider Portal", "Team 13", "ext"), "psp": paypal,
    "mail": ("Mail delivery", "SMTP or Resend", "ext")
}, [
    ("web","gw","HTTP / WebSocket"), ("gw","discovery","resolves instances"),
    ("gw","identity","login / profile"), ("gw","booking","quotes / orders"),
    ("gw","payment","retry / callback"), ("gw","rating","reviews"),
    ("gw","search","catalogue"), ("gw","member","route configured"),
    ("gw","notify","inbox / WS"), ("gw","redis","throttle / revocation"),
    ("notify","redis","STOMP revocation"), ("identity","redis","routing"), ("rating","redis","cache"),
    ("identity","mail","activation"), ("notify","mail","confirmation"),
    ("payment","psp","HTTPS"), ("bus","pp","requests / events"), ("pp","bus","decisions"),
    ("booking","payment","HTTP checkout / refund"), ("payment","booking","HTTP quote / order"),
    ("booking","identity","HTTP contact"), ("notify","identity","HTTP contact"),
    *[(s,"db","JDBC") for s in ("identity","rating","member","booking","payment","notify")],
    *[(s,"bus",action) for s,action in [("booking","PP flows / snapshots"),("payment","winner"),
       ("rating","reviews / stats"),("search","PP-01 to 03"),("notify","consume status")]]
])
draw("booking", "02   Booking components", {
    "gw":gateway, "pay":payment, "identity":identity, "bus":broker,
    "api":("BookingController","HTTP-18, 19, 20, 31","app"),
    "quote":("QuoteService / HoldReleaseService","Validate dates and manage holds","app"),
    "order":("OrderService / BookingList","Claim keys and group stays","app"),
    "paid":("PaidBookingService","Submit once and reconcile","app"),
    "refund":("CompensationService","Refund rejected paid orders","app"),
    "listeners":("Kafka listeners","Payment, partner and review events","app"),
    "snap":("ReservationSnapshots","Apply newer versions only","app"),
    "db":("booking_db","Orders, quotes, requests, inbox, outbox","data"),
    "relay":("OutboxRelay","Publish committed records","app")
}, [
    ("gw","api","customer routes"),("api","quote","hold / release"),("api","order","create / list"),
    ("order","pay","HTTP checkout"),("order","db","persist before checkout"),
    ("quote","bus","PP-08 request/reply"),("quote","db","quote and PP-10"),
    ("bus","listeners","winner / PP reply / CP-01"),("listeners","paid","deduplicate"),
    ("paid","identity","HTTP contact"),("paid","db","PP-04 / PP-06b"),
    ("paid","snap","accepted / changed"),("snap","db","state and status event"),
    ("paid","db","rejection: pending compensation + ID"),
    ("db","refund","compensateDue claims work"),("refund","db","record outcome"),("refund","pay","HTTP stable operation ID"),
    ("db","relay","poll"),("relay","bus","deliver")
])
draw("payment", "03   Payment components", {
    "gw":gateway, "booking":booking, "psp":paypal, "bus":broker,
    "query":("PaymentQueries","Provider eligibility and owned status","app"),
    "retry":("PaymentAttemptService","Check hold and reconcile first","app"),
    "checkout":("CheckoutService","Claim attempt and create order","app"),
    "callback":("PayPalCallbackController","Return, cancel and webhook","app"),
    "webhook":("WebhookService","Verify and deduplicate","app"),
    "settle":("SettlementService","Select one winner under lock","app"),
    "sweep":("ReconciliationSweep","Recheck unresolved attempts","app"),
    "refund":("RefundService","Compensate one capture","app"),
    "adapter":("PayPalAdapter","OAuth and provider requests","app"),
    "db":("payment_db","Attempts, gateway events, refunds, outbox","data"),
    "relay":("OutboxRelay","Publish the winning payment","app")
}, [
    ("gw","query","HTTP-28 / 29"),("query","booking","HTTP quote"),
    ("gw","retry","HTTP-30"),("retry","booking","HTTP order"),("retry","checkout","new attempt"),
    ("booking","checkout","HTTP first attempt"),("booking","refund","HTTP rejection"),
    ("gw","callback","browser / PSP"),("callback","webhook","signed event"),
    ("callback","settle","return / cancel"),("webhook","settle","verified event"),
    ("sweep","settle","query outcome"),("retry","settle","unknown attempt"),
    ("settle","db","queue extra capture refund"),
    ("db","sweep","dueLate refunds"),("sweep","refund","compensateLate(paymentId)"),("adapter","psp","HTTPS"),
    *[(s,"adapter",a) for s,a in [("checkout","create"),("refund","refund"),("settle","capture / query"),("webhook","verify")]],
    *[(s,"db","JDBC") for s in ("checkout","refund","query")],
    ("db","relay","poll"),("relay","bus","payment.attempt.succeeded")
])
