# #62 · Paid booking · joint test log

Snapshot 2026-12-26T21:04:14+07:00

CP backend a1031f1831533c778517663cdc0739277cfac853. PP staging d7281de7fe5eaf0638e346e4bb09a66179f1a17a (Khoa).
Local CP stack with a filtered relay to Machine 4. The PP service and PayPal Sandbox are live. CP-04 uses a STANDARD fixture scoped to two synthetic customers. Provider 11111111-1111-1111-1111-111111111111 on platform-14.
The initial main frontend showed Page not found after payment. PR #141 assets were loaded locally after the first return. No merge.

## Outcome

The four booking scenarios passed at the CP ↔ PP boundary, with a scoped CP-04 fixture. All three paid orders reached BOOKING_ACCEPTED and APPROVED via CP-01. Mailpit received three confirmations. The last-room hold was released. Machine 4 records show the same reservation on every retry and lookup. PP database uniqueness has not been independently verified. UI integration and reviewer sign-off remain separate.

## Cases

- decline-order · order d50d70bc-c5f7-4a48-98eb-862b3041ad23 · quote ea77d374-442a-49be-aa55-e41b1abfb83d · payment 476eb182-85f3-4f64-9286-9526ca542a57
- happy-order · order e6a3c9b1-93c3-4124-9014-fb8be491e9bd · quote 93224c65-dc84-4b65-b9db-22267b2169be · payment 4f307709-2e1b-486b-a861-fae9e3a9fc43
- lost-order · order 9629d041-0673-4382-819a-5ac41a957117 · quote a12712ec-f144-43e1-a581-4c72ab7dcd67 · payment 132cce88-6526-43d9-ba5d-d2c673848fc1
- retry-order · order d50d70bc-c5f7-4a48-98eb-862b3041ad23 · quote ea77d374-442a-49be-aa55-e41b1abfb83d · payment af3998ff-0dbc-4416-977c-23ce7c0eb7cf

The first decline used a simulated callback with PayPal sandbox INSTRUMENT_DECLINED on an isolated test adapter. HTTP-30 returned 202 twice for the same key with a single new payment. The lost-reply test discards PP-04 replies for order 9629d041 only, after they reach Machine 4.

## CP evidence

Order, state, PP booking, PP status, compensation attempts, reconciliation attempts

~~~
e6a3c9b1-93c3-4124-9014-fb8be491e9bd|BOOKING_ACCEPTED|3a0a8ceb-4946-4891-8d60-46b7c1a0c77e|APPROVED|0|0
9629d041-0673-4382-819a-5ac41a957117|BOOKING_ACCEPTED|39c6ca33-9d1c-4173-a865-a0df6fc134eb|APPROVED|0|1
d50d70bc-c5f7-4a48-98eb-862b3041ad23|BOOKING_ACCEPTED|89b2aea4-4fae-42c1-9bed-ffa8859809ba|APPROVED|0|0

Order, payment, status, failure, winner, capture UTC. Last line is refund count.
e6a3c9b1-93c3-4124-9014-fb8be491e9bd|4f307709-2e1b-486b-a861-fae9e3a9fc43|SUCCEEDED||t|2026-12-26 13:58:36+00
9629d041-0673-4382-819a-5ac41a957117|132cce88-6526-43d9-ba5d-d2c673848fc1|SUCCEEDED||t|2026-12-26 14:01:33+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23|476eb182-85f3-4f64-9286-9526ca542a57|FAILED|INSTRUMENT_DECLINED|f|
d50d70bc-c5f7-4a48-98eb-862b3041ad23|af3998ff-0dbc-4416-977c-23ce7c0eb7cf|SUCCEEDED||t|2026-12-26 14:01:46+00
0

Request, attempts, state, correlation
QUOTE_AND_HOLD|1|REPLIED|9501c562-1de8-48c1-881b-9373906b8cc3
QUOTE_AND_HOLD|1|REPLIED|2abe0afd-8d10-4fd7-b118-630353793a48
QUOTE_AND_HOLD|1|REPLIED|5487e26a-639f-4ee2-997c-d0ff01d4ceb4
CREATE_BOOKING|1|REPLIED|e3779e96-d810-4c06-9ccf-0ca73a2ac5cb
QUOTE_AND_HOLD|1|REPLIED|0236854c-6761-40e3-8321-5111400bdb33
QUOTE_AND_HOLD|1|REPLIED|b0eee576-6ebb-4a89-bad8-af3b85495dc7
CREATE_BOOKING|4|FAILED|86290d80-4a22-4c32-b81a-da5ce5baa976
RELEASE_HOLD|1|REPLIED|3ec69289-6018-4860-98d2-89214b9b946d
CREATE_BOOKING|1|REPLIED|080615e9-5758-466f-8f12-87e41519d68b
LOOKUP_BOOKING|1|REPLIED|17c77fd6-e008-40b4-abd0-c818c40b2578

Room, check-in, quote, state, error
5c36e555-0462-44ab-8eb9-ae6e63d9913c|2027-01-10|93224c65-dc84-4b65-b9db-22267b2169be|CONVERTED|
5c36e555-0462-44ab-8eb9-ae6e63d9913c|2027-01-12|a12712ec-f144-43e1-a581-4c72ab7dcd67|CONVERTED|
5c36e555-0462-44ab-8eb9-ae6e63d9913c|2027-01-14|ea77d374-442a-49be-aa55-e41b1abfb83d|CONVERTED|
c2e12231-eb2d-4978-aea5-549fcd6ad587|2027-01-10|27412177-5855-4f6f-a4ca-4042ac2f8d33|RELEASED|
c2e12231-eb2d-4978-aea5-549fcd6ad587|2027-01-10||UNAVAILABLE|ROOM_NOT_AVAILABLE
~~~

## Relay timeline (UTC, destination offsets)

~~~
2026-12-26T13:56:32.892Z rs.pp.booking.request 1 booking.quote.request 9501c562-1de8-48c1-881b-9373906b8cc3 1 {'quoteRequestId': 'ea4db5e0-8a38-409d-ae4a-4081bb997190'}
2026-12-26T13:56:33.116Z rs.cp.customer.response 0 membership.get.request fc97482d-f8e7-4411-919f-a4d444c20a91 1 {}
2026-12-26T13:56:33.188Z rs.pp.booking.response 0 booking.quote.response 9501c562-1de8-48c1-881b-9373906b8cc3 1 {'quoteId': '93224c65-dc84-4b65-b9db-22267b2169be', 'quoteRequestId': 'ea4db5e0-8a38-409d-ae4a-4081bb997190'}
2026-12-26T13:57:39.939Z rs.pp.booking.request 2 booking.quote.request 2abe0afd-8d10-4fd7-b118-630353793a48 1 {'quoteRequestId': 'bc7dc0de-ef90-4031-ae12-8306719bfd03'}
2026-12-26T13:57:40.124Z rs.cp.customer.response 1 membership.get.request 1552bc5f-6487-42f7-8d2b-1746a1c6f069 1 {}
2026-12-26T13:57:40.237Z rs.pp.booking.response 1 booking.quote.response 2abe0afd-8d10-4fd7-b118-630353793a48 1 {'quoteId': 'a12712ec-f144-43e1-a581-4c72ab7dcd67', 'quoteRequestId': 'bc7dc0de-ef90-4031-ae12-8306719bfd03'}
2026-12-26T13:58:27.647Z rs.pp.booking.request 3 booking.quote.request 5487e26a-639f-4ee2-997c-d0ff01d4ceb4 1 {'quoteRequestId': '00413183-e1de-4019-8864-02de6084dfac'}
2026-12-26T13:58:27.760Z rs.cp.customer.response 2 membership.get.request 2e303ff5-0407-410f-a1e8-f843f09192fa 1 {}
2026-12-26T13:58:27.882Z rs.pp.booking.response 2 booking.quote.response 5487e26a-639f-4ee2-997c-d0ff01d4ceb4 1 {'quoteId': 'ea77d374-442a-49be-aa55-e41b1abfb83d', 'quoteRequestId': '00413183-e1de-4019-8864-02de6084dfac'}
2026-12-26T13:58:38.531Z rs.pp.booking.request 4 booking.create.request e3779e96-d810-4c06-9ccf-0ca73a2ac5cb 1 {'orderId': 'e6a3c9b1-93c3-4124-9014-fb8be491e9bd', 'quoteId': '93224c65-dc84-4b65-b9db-22267b2169be', 'quoteRequestId': 'ea4db5e0-8a38-409d-ae4a-4081bb997190', 'idempotencyKey': 'booking-e6a3c9b1-93c3-4124-9014-fb8be491e9bd-v1'}
2026-12-26T13:58:38.748Z rs.pp.booking.response 3 booking.create.response e3779e96-d810-4c06-9ccf-0ca73a2ac5cb 1 {'orderId': 'e6a3c9b1-93c3-4124-9014-fb8be491e9bd', 'bookingId': '3a0a8ceb-4946-4891-8d60-46b7c1a0c77e', 'orderDecision': 'ACCEPTED'}
2026-12-26T14:00:14.808Z rs.pp.booking.outcome 0 booking.outcome.changed 323fe1b9-bb29-49d4-94d5-a3be2eba5bf8 None {'orderId': 'e6a3c9b1-93c3-4124-9014-fb8be491e9bd', 'bookingId': '3a0a8ceb-4946-4891-8d60-46b7c1a0c77e', 'status': 'APPROVED'}
2026-12-26T14:01:19.829Z rs.pp.booking.request 5 booking.quote.request 0236854c-6761-40e3-8321-5111400bdb33 1 {'quoteRequestId': 'cf01e911-f2e6-430a-b540-925dce865dcc'}
2026-12-26T14:01:19.874Z rs.pp.booking.request 6 booking.quote.request b0eee576-6ebb-4a89-bad8-af3b85495dc7 1 {'quoteRequestId': '6a229c01-4f29-4014-9afb-a168b1820ddd'}
2026-12-26T14:01:19.917Z rs.cp.customer.response 3 membership.get.request 084f306b-5754-4d3c-a7f3-8fd2cdae3ba3 1 {}
2026-12-26T14:01:20.026Z rs.pp.booking.response 4 booking.quote.response 0236854c-6761-40e3-8321-5111400bdb33 1 {'quoteId': '27412177-5855-4f6f-a4ca-4042ac2f8d33', 'quoteRequestId': 'cf01e911-f2e6-430a-b540-925dce865dcc'}
2026-12-26T14:01:20.140Z rs.cp.customer.response 4 membership.get.request 2c17b8e5-44e8-4155-9a98-dfc33e4be37c 1 {}
2026-12-26T14:01:20.255Z rs.pp.booking.response 5 booking.quote.response b0eee576-6ebb-4a89-bad8-af3b85495dc7 1 {}
2026-12-26T14:01:34.906Z rs.pp.booking.request 7 booking.create.request 86290d80-4a22-4c32-b81a-da5ce5baa976 1 {'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'quoteId': 'a12712ec-f144-43e1-a581-4c72ab7dcd67', 'quoteRequestId': 'bc7dc0de-ef90-4031-ae12-8306719bfd03', 'idempotencyKey': 'booking-9629d041-0673-4382-819a-5ac41a957117-v1'}
2026-12-26T14:01:34.990Z DROP booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976
2026-12-26T14:01:37.968Z rs.pp.booking.request 8 booking.quote.release.request 3ec69289-6018-4860-98d2-89214b9b946d 1 {'quoteId': '27412177-5855-4f6f-a4ca-4042ac2f8d33', 'quoteRequestId': 'cf01e911-f2e6-430a-b540-925dce865dcc', 'idempotencyKey': 'cp-release-cf01e911-f2e6-430a-b540-925dce865dcc'}
2026-12-26T14:01:38.046Z rs.pp.booking.response 6 booking.quote.release.response 3ec69289-6018-4860-98d2-89214b9b946d 1 {'quoteId': '27412177-5855-4f6f-a4ca-4042ac2f8d33'}
2026-12-26T14:01:40.423Z rs.pp.booking.request 9 booking.create.request 86290d80-4a22-4c32-b81a-da5ce5baa976 2 {'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'quoteId': 'a12712ec-f144-43e1-a581-4c72ab7dcd67', 'quoteRequestId': 'bc7dc0de-ef90-4031-ae12-8306719bfd03', 'idempotencyKey': 'booking-9629d041-0673-4382-819a-5ac41a957117-v1'}
2026-12-26T14:01:40.566Z DROP booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976
2026-12-26T14:01:45.455Z rs.pp.booking.request 10 booking.create.request 86290d80-4a22-4c32-b81a-da5ce5baa976 3 {'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'quoteId': 'a12712ec-f144-43e1-a581-4c72ab7dcd67', 'quoteRequestId': 'bc7dc0de-ef90-4031-ae12-8306719bfd03', 'idempotencyKey': 'booking-9629d041-0673-4382-819a-5ac41a957117-v1'}
2026-12-26T14:01:45.529Z DROP booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976
2026-12-26T14:01:47.986Z rs.pp.booking.request 11 booking.create.request 080615e9-5758-466f-8f12-87e41519d68b 1 {'orderId': 'd50d70bc-c5f7-4a48-98eb-862b3041ad23', 'quoteId': 'ea77d374-442a-49be-aa55-e41b1abfb83d', 'quoteRequestId': '00413183-e1de-4019-8864-02de6084dfac', 'idempotencyKey': 'booking-d50d70bc-c5f7-4a48-98eb-862b3041ad23-v1'}
2026-12-26T14:01:48.059Z rs.pp.booking.response 7 booking.create.response 080615e9-5758-466f-8f12-87e41519d68b 1 {'orderId': 'd50d70bc-c5f7-4a48-98eb-862b3041ad23', 'bookingId': '89b2aea4-4fae-42c1-9bed-ffa8859809ba', 'orderDecision': 'ACCEPTED'}
2026-12-26T14:01:50.548Z rs.pp.booking.request 12 booking.create.request 86290d80-4a22-4c32-b81a-da5ce5baa976 4 {'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'quoteId': 'a12712ec-f144-43e1-a581-4c72ab7dcd67', 'quoteRequestId': 'bc7dc0de-ef90-4031-ae12-8306719bfd03', 'idempotencyKey': 'booking-9629d041-0673-4382-819a-5ac41a957117-v1'}
2026-12-26T14:01:50.620Z DROP booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976
2026-12-26T14:01:56.546Z rs.pp.booking.request 13 booking.lookup.request 17c77fd6-e008-40b4-abd0-c818c40b2578 1 {'orderId': '9629d041-0673-4382-819a-5ac41a957117'}
2026-12-26T14:01:56.621Z rs.pp.booking.response 8 booking.lookup.response 17c77fd6-e008-40b4-abd0-c818c40b2578 1 {'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'bookingId': '39c6ca33-9d1c-4173-a865-a0df6fc134eb', 'orderDecision': 'ACCEPTED'}
2026-12-26T14:04:08.441Z rs.pp.booking.outcome 1 booking.outcome.changed c3d6a641-32ce-44da-9821-bc564442a587 None {'orderId': 'd50d70bc-c5f7-4a48-98eb-862b3041ad23', 'bookingId': '89b2aea4-4fae-42c1-9bed-ffa8859809ba', 'status': 'APPROVED'}
2026-12-26T14:04:08.446Z rs.pp.booking.outcome 2 booking.outcome.changed 5332aca9-bb66-4f49-8c76-b1582736c55e None {'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'bookingId': '39c6ca33-9d1c-4173-a865-a0df6fc134eb', 'status': 'APPROVED'}
~~~

## Findings and follow-up

- Happy path passed at the booking and payment layers. PP accepted a single PP-04, then sent CP-01 APPROVED at 21:00:14 ICT. HTTP-20 reflected APPROVED. Mailpit received one confirmation at this checkpoint. One USD 50 sandbox capture and no refund.
- CP frontend (Long, #66) needs the /payments/:paymentId page on the integrated build. It was absent on main at the first redirect. The local #141 preview includes the route.
- CP Booking (Dinh) to verify HTTP-21 before the integrated UI retest. The authenticated GET /api/v1/bookings/{orderId} returned 404 for the same owner whose HTTP-20 list contained the order.
- CP Membership (Tri, #59) to replace the scoped CP-04 fixture before full-stack sign-off.
~~~
auth/login 200
200
{'orderId': 'd50d70bc-c5f7-4a48-98eb-862b3041ad23', 'bookingId': '89b2aea4-4fae-42c1-9bed-ffa8859809ba', 'orderStatus': 'BOOKING_ACCEPTED', 'reservationStatus': 'APPROVED', 'group': 'PENDING_AND_ACTIVE'}
{'orderId': '9629d041-0673-4382-819a-5ac41a957117', 'bookingId': '39c6ca33-9d1c-4173-a865-a0df6fc134eb', 'orderStatus': 'BOOKING_ACCEPTED', 'reservationStatus': 'APPROVED', 'group': 'PENDING_AND_ACTIVE'}
{'orderId': 'e6a3c9b1-93c3-4124-9014-fb8be491e9bd', 'bookingId': '3a0a8ceb-4946-4891-8d60-46b7c1a0c77e', 'orderStatus': 'BOOKING_ACCEPTED', 'reservationStatus': 'APPROVED', 'group': 'PENDING_AND_ACTIVE'}
HTTP-21 404
mail ['Your RoomScanner booking is confirmed', 'Your RoomScanner booking is confirmed', 'Your RoomScanner booking is confirmed']
decline-order.json 200 PAYER_ACTION_REQUIRED []
retry-order.json 200 COMPLETED [('COMPLETED', {'currency_code': 'USD', 'value': '50.00'})]
happy-order.json 200 COMPLETED [('COMPLETED', {'currency_code': 'USD', 'value': '50.00'})]
lost-order.json 200 COMPLETED [('COMPLETED', {'currency_code': 'USD', 'value': '50.00'})]
~~~

## Checkpoint observations

- Retry. The injected first decline left the PayPal order unapproved, with no capture. CP marked the attempt FAILED. The next payment won, with one PP-04 and no release for that quote. The only PP-10 in the run was cleanup for the last-room race.
- Last room. Two distinct customers simultaneously requested 10–11 Jan 2027. The relay forwarded both requests before either reply. HTTP-18 returned 200 HELD and 409 QUOTE_NOT_AVAILABLE. PP returned ROOM_NOT_AVAILABLE. Explicit release after the test was acknowledged.
- Lost reply. The relay withheld all four responses for a single PP-04 correlation and business key. The four responses and the subsequent PP-06b identify one reservation. A direct PP database count is for Khoa to confirm.
- Financial check. Three USD 50 sandbox captures, one per order. The first failed attempt had no capture. Zero CP refunds at observation time.

## Machine 4 reply offsets and CP transition history

~~~
3 booking.quote.response 9501c562-1de8-48c1-881b-9373906b8cc3 1 None None None None
4 booking.quote.response 2abe0afd-8d10-4fd7-b118-630353793a48 1 None None None None
5 booking.quote.response 5487e26a-639f-4ee2-997c-d0ff01d4ceb4 1 None None None None
6 booking.create.response e3779e96-d810-4c06-9ccf-0ca73a2ac5cb 1 3a0a8ceb-4946-4891-8d60-46b7c1a0c77e ACCEPTED None None
7 booking.quote.response 0236854c-6761-40e3-8321-5111400bdb33 1 None None None None
8 booking.quote.response b0eee576-6ebb-4a89-bad8-af3b85495dc7 1 None None None ROOM_NOT_AVAILABLE
9 booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976 1 39c6ca33-9d1c-4173-a865-a0df6fc134eb ACCEPTED None None
10 booking.quote.release.response 3ec69289-6018-4860-98d2-89214b9b946d 1 None None RELEASED None
11 booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976 2 39c6ca33-9d1c-4173-a865-a0df6fc134eb ACCEPTED None None
12 booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976 3 39c6ca33-9d1c-4173-a865-a0df6fc134eb ACCEPTED None None
13 booking.create.response 080615e9-5758-466f-8f12-87e41519d68b 1 89b2aea4-4fae-42c1-9bed-ffa8859809ba ACCEPTED None None
14 booking.create.response 86290d80-4a22-4c32-b81a-da5ce5baa976 4 39c6ca33-9d1c-4173-a865-a0df6fc134eb ACCEPTED None None
15 booking.lookup.response 17c77fd6-e008-40b4-abd0-c818c40b2578 1 39c6ca33-9d1c-4173-a865-a0df6fc134eb ACCEPTED None None
e6a3c9b1-93c3-4124-9014-fb8be491e9bd||PAYMENT_PENDING|Order created from quote|2026-12-26 13:56:37.703042+00
9629d041-0673-4382-819a-5ac41a957117||PAYMENT_PENDING|Order created from quote|2026-12-26 13:57:40.470893+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23||PAYMENT_PENDING|Order created from quote|2026-12-26 13:58:28.119923+00
e6a3c9b1-93c3-4124-9014-fb8be491e9bd|PAYMENT_PENDING|PAYMENT_VERIFIED|Winning payment verified by Payment|2026-12-26 13:58:37.584352+00
e6a3c9b1-93c3-4124-9014-fb8be491e9bd|PAYMENT_VERIFIED|BOOKING_SUBMISSION_PENDING|PP-04 queued|2026-12-26 13:58:37.584352+00
e6a3c9b1-93c3-4124-9014-fb8be491e9bd||PENDING|PP reservation snapshot v1|2026-12-26 13:58:38.748939+00
e6a3c9b1-93c3-4124-9014-fb8be491e9bd|BOOKING_SUBMISSION_PENDING|BOOKING_ACCEPTED|PP accepted the order|2026-12-26 13:58:38.748939+00
e6a3c9b1-93c3-4124-9014-fb8be491e9bd|PENDING|APPROVED|PP reservation snapshot v2|2026-12-26 14:00:14.812705+00
9629d041-0673-4382-819a-5ac41a957117|PAYMENT_PENDING|PAYMENT_VERIFIED|Winning payment verified by Payment|2026-12-26 14:01:34.531226+00
9629d041-0673-4382-819a-5ac41a957117|PAYMENT_VERIFIED|BOOKING_SUBMISSION_PENDING|PP-04 queued|2026-12-26 14:01:34.531226+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23|PAYMENT_PENDING|PAYMENT_VERIFIED|Winning payment verified by Payment|2026-12-26 14:01:47.095476+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23|PAYMENT_VERIFIED|BOOKING_SUBMISSION_PENDING|PP-04 queued|2026-12-26 14:01:47.095476+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23||PENDING|PP reservation snapshot v1|2026-12-26 14:01:48.059468+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23|BOOKING_SUBMISSION_PENDING|BOOKING_ACCEPTED|PP accepted the order|2026-12-26 14:01:48.059468+00
9629d041-0673-4382-819a-5ac41a957117|BOOKING_SUBMISSION_PENDING|RECONCILIATION_REQUIRED|No PP-04 reply after 4 sends|2026-12-26 14:01:55.106924+00
9629d041-0673-4382-819a-5ac41a957117||PENDING|PP reservation snapshot v1|2026-12-26 14:01:56.622279+00
9629d041-0673-4382-819a-5ac41a957117|RECONCILIATION_REQUIRED|BOOKING_ACCEPTED|PP accepted the order|2026-12-26 14:01:56.622279+00
d50d70bc-c5f7-4a48-98eb-862b3041ad23|PENDING|APPROVED|PP reservation snapshot v2|2026-12-26 14:04:08.443779+00
9629d041-0673-4382-819a-5ac41a957117|PENDING|APPROVED|PP reservation snapshot v2|2026-12-26 14:04:08.458433+00
~~~
