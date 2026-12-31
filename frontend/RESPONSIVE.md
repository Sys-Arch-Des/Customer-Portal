# M2-56 · Responsive checks

[Issue #80](https://github.com/Sys-Arch-Des/Customer-Portal/issues/80) covers the routes in [App.tsx](src/App.tsx). Run the following from `frontend` with Node 22 and Chrome installed (Edge on Windows). To override the browser, set `BROWSER_CHANNEL` to `chrome` or `msedge`.

```sh
npm ci
npm run build
npm test
npm run test:responsive
```

[The browser test](tests/responsive.mjs) serves the production build on loopback. It uses synthetic gateway responses, intercepts the booking socket and fixes the clock before the sample stay. Set `SHOTS` to a directory outside the repository for optional viewport captures at 320, 390 and 1120 px.

## Coverage

Each of the 36 states is measured at **320, 390, 581, 768, 1120 and 1440 CSS pixels**. The 581 px case exercises the header immediately above the bottom navigation breakpoint. The 390 and 1120 px cases match the mobile and desktop frame widths.

| Area | States | Count |
| --- | --- | ---: |
| Entry and identity | Guest home, signed-in home, register, login, activation without a token, Google callback without credentials, logout confirmation, profile, unknown URL | 9 |
| Search | Results with converted prices, provider rooms, room detail | 3 |
| Notifications | Inbox with an unread booking update | 1 |
| Reviews | Public reviews, my reviews, archive dialog, edit, eligible stay picker, write with a selected category | 6 |
| Booking | Guest counts, held quote, payment choice, order status, payment return, pending and active, not reviewed, empty past | 8 |
| Membership | Standard customer's offer, Premium purchase screen, active membership with the Premium header badge | 3 |
| Events | Regional list, favourites, event detail, admin list, create and edit | 6 |

The test rejects overflowing phone navigation labels, horizontal overflow, off-screen controls, split booking tabs and undersized navigation and mobile category targets. It also checks keyboard access to photo upload, the passport hint with and without a validation error, rating stability when Clear appears and whether the PayPal button can be clicked without submitting a payment.

## Differences from the wireframes

Comparison uses frame dimensions and layer labels from the [Customer Portal page](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=34-2). The Figma render quota prevented a pixel comparison.

| Reference | Current implementation and reason |
| --- | --- |
| [Mobile search](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=226-86) | Separate city, country, date and guest inputs expose the API criteria. Room types and services remain selectable. Results include nightly rates and totals. The bottom bar has five destinations including Membership and Events. Account access stays in the header and on Home. |
| [Premium membership](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-7097) | The purchase screen shows the USD price because no exchange rate is available. The [membership module](src/modules/membership/README.md) lists the remaining differences. |
| [Write a review](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=226-325) and [My Reviews](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=226-420) | Category stars sit below their labels on phones to keep five touch targets in one row. The current API supports publishing, editing and archiving. The UI offers provider and rating filters without draft saving or an archived list. |
| [My bookings](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-2579) | Uses the HTTP-20 groups from M2-42. The three mobile controls share one row with counts below the labels. These replace the earlier Upcoming, Completed and Cancelled grouping. |
| [Checkout](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-3672) | PayPal availability comes from the gateway. The stay summary stacks below the action on narrow screens. The test stops before the external redirect. |
| [Profile](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-6483) and [login](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-5535) | Profile editing is inline with a photo control above the mobile form. Passport guidance stays visible while typing. Google sign-in depends on deployment configuration. |
| [Regional events and administration](https://www.figma.com/design/rhGuRCeVyLUH0u2fOuENR1/RoomScanner?node-id=221-7686) | The [events module](src/modules/events/README.md) uses text-only listings because the API has no event images. Stay suggestions are tracked separately in M2-44. |
| Home and recovery | Home provides direct stay and account links using the shared fonts. Placeholder destinations for unfinished modules are omitted. Recovery and unknown URLs retain their existing actions. |

Live partner responses, STOMP reconnect, payment redirects and Machine 3 deployment need separate integration evidence.
