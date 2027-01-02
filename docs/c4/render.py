"""Generate the main branch baseline and the separate M2-70 transport views."""
from html import escape
from pathlib import Path
import subprocess

ROOT = Path(__file__).resolve().parent
COLORS = {"app": "#124978", "data": "#17655D", "ext": "#475569", "broker": "#753B65"}


def draw(name, title, nodes, edges, kafka):
    folder = ROOT / "kafka" if kafka else ROOT
    folder.mkdir(exist_ok=True)
    revision = "M2-70  /  PR #145" if kafka else "main  /  fcc8def"
    lines = ['digraph G {', 'graph [rankdir=TB bgcolor="white" pad=.3 nodesep=.38 ranksep=.65 '
             'fontname="Helvetica" fontcolor="#15304A" fontsize=21 labelloc=t labeljust=l '
             f'label="{title}   /   {revision}\\n "]',
             'node [shape=box style="rounded,filled" fontname=Helvetica fontcolor=white margin=".18,.12"]',
             'edge [fontname=Helvetica fontsize=10 color="#71849B" fontcolor="#334155" arrowsize=.65]']
    for key, (label, text, kind) in nodes.items():
        lines.append(f'{key} [color="{COLORS[kind]}" label=<<B>{escape(label)}</B><BR/>'
                     f'<FONT POINT-SIZE="11">{escape(text)}</FONT>>]')
    for source, target, action in edges:
        assert source in nodes and target in nodes
        style = ''
        if action.startswith('~'):
            action = action[1:]
            style = 'dir=both'
        elif action.startswith('@'):
            action = ('Kafka ' if kafka else 'HTTP ') + action[1:]
            style = 'color="#753B65" fontcolor="#753B65" style=dashed' if kafka else 'style=dashed'
        lines.append(f'{source} -> {target} [label="{action}" {style}]')
    subprocess.run(["dot", "-Tsvg", "-o", str(folder / (name + ".svg"))],
                   input="\n".join(lines + ["}"]), text=True, check=True)


gateway = ("API Gateway", "Spring Cloud Gateway · 8080", "app")
broker = ("Kafka · Machine 4", "Partner topics and CP events", "broker")
paypal = ("PayPal", "Orders, captures, refunds and payouts", "ext")
booking = ("Booking", "Spring Boot · 8005", "app")
payment = ("Payment", "Spring Boot · 8006", "app")
identity = ("Identity", "Spring Boot · 8001", "app")
bank = ("Vietcombank", "USD transfer rate", "ext")
member = ("Membership and events", "Spring Boot · 8004", "app")


def render(kafka):
    draw("containers", "01   Customer Portal backend", {
        "web": ("Customer SPA", "React · Nginx", "ext"), "gw": gateway,
        "discovery": ("Discovery", "Eureka · 8761", "app"),
        "identity": identity, "booking": booking, "payment": payment,
        "search": ("Search catalogue", "Spring Boot · 8002", "app"),
        "rating": ("Rating", "Spring Boot · 8003", "app"), "member": member,
        "notify": ("Notification", "Spring Boot · 8007", "app"),
        "redis": ("Redis", "Limits, revocation, routing and cache", "data"),
        "db": ("PostgreSQL", "Service databases and shards", "data"),
        "bus": broker, "pp": ("Provider Portal", "Team 13", "ext"), "psp": paypal,
        "pms": ("Shared PMS · Machine 5", "Kafka · partner inventory", "ext"),
        "mail": ("Mail delivery", "SMTP or Resend", "ext"), "bank": bank,
        "google": ("Google", "Sign-in", "ext"), "cloud": ("Cloudinary", "Avatar upload", "ext")
    }, [
        ("web","gw","HTTP / WebSocket"), ("web","cloud","signed upload"),
        ("gw","discovery","resolves instances"), ("gw","identity","account"),
        ("gw","booking","stays"), ("gw","payment","payments / FX"), ("gw","rating","reviews"),
        ("gw","search","catalogue"), ("gw","member","Premium / events"),
        ("gw","notify","inbox / WS"), ("gw","redis","limits / revocation"),
        ("notify","redis","revocation"), ("identity","redis","routing"), ("rating","redis","cache"),
        ("identity","google","ID token"), ("identity","mail","activation"), ("notify","mail","updates"),
        ("payment","psp","HTTPS"), ("payment","bank","FX fallback"), ("search","pms","search / details"),
        ("bus","pp","~requests / decisions / events"),
        ("booking","payment","@checkout / refund"), ("payment","booking","@quote / order / binding"),
        ("booking","identity","@contact"), ("notify","identity","@contact"),
        *[(s,"db","JDBC") for s in ("identity","rating","member","booking","payment","notify")],
        *[(s,"bus",action) for s,action in [("booking","holds / reservations"),("payment","settlement / PP-09"),
           ("rating","reviews / stats"),("search","PP-01 to 03"),("identity","activation"),
           ("member","checkout / suggestions"),("notify","consume events")]]
    ], kafka)

    draw("booking", "02   Booking components", {
        "gw":gateway, "pay":payment, "identity":identity, "bus":broker,
        "api":("BookingController · BookingDetailsController","HTTP-18 to 22 and 31","app"),
        "quote":("QuoteService · HoldReleaseService","Validate dates and manage holds","app"),
        "order":("OrderService · BookingList","Claim keys and group stays","app"),
        "cancel":("CancellationService","Deduplicate requests and settle PP-05","app"),
        "reads":("InternalQuoteHandler · InternalOrderHandler" if kafka else "InternalQuoteController · InternalOrderController",
                 "Owned reads and accepted booking binding","app"),
        "paid":("PaidBookingService","Submit and reconcile by order ID","app"),
        "refund":("CompensationService","Claim due rejection refunds","app"),
        "listeners":("Kafka listeners","Payment, partner and review events","app"),
        "snap":("ReservationSnapshots","Apply newer versions only","app"),
        "db":("booking_db","Orders, quotes, inbox and outbox","data"),
        "relay":("OutboxRelay","Publish committed records","app")
    }, [
        ("gw","api","customer routes"),("api","quote","hold / release"),("api","order","create / list"),
        ("api","cancel","HTTP-22"),("api","db","order details"),("cancel","db","PP-05 + request state"),
        ("pay","reads","@quote / order / binding"),("reads","db","verify ownership / IDs"),
        ("order","pay","@payment.checkout"),("order","db","claim before checkout"),
        ("quote","bus","PP-08 request/reply"),("quote","db","quote and PP-10"),
        ("bus","listeners","winner / PP replies / CP-01"),("listeners","paid","deduplicate"),
        ("listeners","cancel","PP-05 decision"),("listeners","db","review projection"),
        ("paid","identity","@identity.contact"),("paid","db","PP-04 / PP-06b / compensation ID"),
        ("paid","snap","accepted / changed"),("snap","db","status / eligibility events"),
        ("db","refund","claim work"),("refund","db","record outcome"),("refund","pay","@payment.refund"),
        ("db","relay","poll"),("relay","bus","deliver")
    ], kafka)

    draw("payment", "03   Payment components", {
        "gw":gateway, "booking":booking, "psp":paypal, "bus":broker, "bank":bank,
        "query":("PaymentQueries","Eligibility and owned status","app"),
        "retry":("PaymentAttemptService","Check hold and reconcile first","app"),
        "checkout":("CheckoutService","Lock charge and claim attempt","app"),
        "mode":("CaptureModePolicy","Pay now or escrow","app"),
        "fx":("FxRates","PayPal, bank or fixed rate","app"),
        "callback":("PayPalCallbackController","Return, cancel and webhook","app"),
        "webhook":("WebhookService","Verify and deduplicate","app"),
        "settle":("SettlementService","Select one winner under lock","app"),
        "sweep":("ReconciliationSweep","Recheck unresolved attempts","app"),
        "refund":("RefundService","Rejection and late capture refunds","app"),
        "ops":("PaymentOperationService","PP-09 operation ledger and CP-05","app"),
        "inbox":("PaymentOperationListener","Deduplicate PP commands","app"),
        "dispatcher":("CheckoutRequestListener","Booking and Premium" if kafka else "Premium checkout","app"),
        "adapter":("PayPalAdapter","OAuth and provider requests","app"),
        "db":("payment_db","Attempts, operations, refunds and outbox","data"),
        "relay":("OutboxRelay","Publish payment events and results","app")
    }, [
        ("gw","query","HTTP-28 / 29"),("query","booking","@booking.quote"),("gw","fx","estimate"),
        ("gw","retry","HTTP-30"),("retry","booking","@booking.order"),("retry","checkout","new attempt"),
        ("booking","dispatcher" if kafka else "checkout","@payment.checkout"),
        ("bus","dispatcher","membership"),("dispatcher","checkout","dispatch"),
        ("booking","refund","@payment.refund"),("checkout","mode","intent"),
        ("checkout","fx","VND to USD"),("fx","bank","fallback"),("fx","adapter","rate"),
        ("bus","inbox","PP-09"),("inbox","ops","accept"),("ops","booking","@booking.binding"),
        ("ops","adapter","release / return / refund"),("ops","db","ledger + ACK / CP-05"),
        ("gw","callback","browser / PSP"),("callback","webhook","signed event"),
        ("callback","settle","return / cancel"),("webhook","settle","verified event"),
        ("sweep","settle","reconcile"),("retry","settle","unknown attempt"),
        ("settle","db","winner / held capture"),
        ("db","sweep","due work"),("sweep","refund","late refund"),("adapter","psp","HTTPS"),
        *[(s,"adapter",a) for s,a in [("checkout","create"),("refund","refund"),("settle","authorize / capture"),("webhook","verify")]],
        *[(s,"db","JDBC") for s in ("checkout","refund","query")],
        ("db","relay","poll"),("relay","bus","winner / ACK / CP-05")
    ], kafka)


if __name__ == "__main__":
    for use_kafka in (False, True):
        render(use_kafka)
