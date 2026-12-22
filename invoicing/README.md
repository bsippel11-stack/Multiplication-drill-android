# Sippel Plumbing (invoice app)

Android app for the plumbing business. Works without internet; copies everything to a Google
Sheet when there's a connection.

## Jobs and invoices
- **Tap an address in a text** and pick *Sippel Plumbing* (or share / select the text's words to
  it). The app finds the text it came from, takes the sender's number and name (from contacts, or
  how they signed it, e.g. "this is Tim"), saves a new job, starts **Google Maps navigation**, and
  starts **counting miles** until you're back home at 890 Broadway Ave, so supply-house and
  hardware-store runs count too. A notification shows the miles and has *End trip*.
  Starting another job while a trip is going ends the first trip there (its miles go to the first job).
- The job's form is the invoice: Quote/Invoice, customer, lines of work, total, payment,
  **Paid in full** (prints PAID IN FULL), notes, expenses, mileage (fills in from the trips).
- **▾ on a line** picks a standard item (Water heater, Sump pump, Garbage disposal, Toilet install,
  Toilet repair, Sink repair, Sink install; edit the list in Settings) and fills in the last price
  charged. A second of the same item fills in the last price for *another one* (a second toilet
  is usually cheaper). Changed prices are remembered when the PDF is made.
- The same item on two lines prints as one line: "Toilet install (Qty 2)" with the prices added.
- **Make PDF** draws the PDF on the phone, laid out like the website's
  (`01.07.26_Tim_Sughroue_Invoice.pdf`), saves it to Downloads › Sippel Invoices, and
  **Send to customer** shares it.

## Gas, car repairs, trips
Home has *Log gas*, *Car repair* and *Start a trip* (an errand without a job); *Trips, gas &
repairs* lists them (tap to edit) with this month's miles and gas.

## Google Sheet
`app/src/main/assets/sheet-script.gs` goes in a new Google Sheet (Extensions › Apps Script),
deployed as a Web app (Execute as: Me, Who has access: Anyone). Its link goes in the app's
Settings. Tabs **Invoices, Trips, Gas, Car repairs** are made as needed; rows are updated by ID,
never duplicated; invoice PDFs are saved in a Drive folder "Sippel Invoices" and linked. Uploads
wait for internet (WorkManager), even with the app closed. The app no longer uses `topdf.php`.

Build: `./gradlew testDebugUnitTest assembleDebug` (needs `local.properties` with `sdk.dir`).
Sample PDFs and screens are drawn to `app/build/pdf-preview` and `app/build/screenshots` by the tests.

## Parts & prices, quotes and visits (v2.14)

- **Parts & prices** (home, or 💲 on a job): Water heater (Rheem → Home Depot, Bradford White → Ferguson;
  size, gas/electric, venting), Garbage disposal (InSinkErator, Home Depot), Sump pump (Zoeller, Ferguson).
  Fittings are added automatically: water heater = 2 × 3/4" ProPress dielectric + 5 ft 3/4" copper;
  sump pump = 10 ft 1-1/2" PVC + male threaded adapter + quiet check valve.
- Each product is picked once from the store's search; after that its page is opened in the background
  (in-app WebView, no login) and the price read from the page. Sales tax: McHenry County 7.0% by default.
- Markup per category (% or $ added), remembered. The invoice gets one line per category: cost with tax
  rounded up to the dollar, plus markup.
- Parts & prices only ever makes a quote (adding to a job turns it into a quote).
- **Create a quote**: pick a past customer or a new one; numbered Q + the invoice number (Q12202026-01).
  Then pick the visit day and time: it shows in **Upcoming jobs** and goes in the Google Calendar named in
  Settings (default "Brachaett"), with the address, work, number and phone, kept up to date.
- **Find a new part**: "cheapest Kohler toilet at Home Depot" opens that search sorted by price; tap the one
  you want and it joins My parts (searchable).

## Claude part search and visit conflicts (v2.17)

- **Find a new part with Claude**: with a Claude API key in Settings (platform.claude.com, $5 of credits),
  "cheapest Kohler toilet at Home Depot" is searched by Claude Haiku 5.5 (web search limited to homedepot.com
  and ferguson.com, about 2–3¢ a search; Sonnet 5.5 selectable, about 9¢). Claude picks the product; its page
  opens and the app reads today's price as usual. No key, or a failure: the store's own search opens instead.
  Uses the official Anthropic Java SDK; the build shrinks it with R8 using the SDK's own rules.
- **Visit conflicts**: picking a visit time lists what's already booked that day (all your calendars plus the
  app's Upcoming jobs), and warns if the time overlaps. It's only a warning: "Keep this time" double-books.

## v2.23: service call and customer calendar invite
- Making a quote PDF without a service call line asks "Add a service call to the quote?" (filled in with the last price charged; "Service call" is also on the ▾ standard items list).
- Sending a quote (or invoice) with a visit still to come attaches a plain calendar invite (.ics: time, address, quote number, no prices) and says the time in the message.

## v2.24: Claude search fix and problem reports
- Fixed: Claude part search crashed on the phone (`KotlinReflectionInternalError ... ServerToolUseBlock$Name`). R8 removed Kotlin metadata from the SDK's classes. `proguard-rules.pro` now matches all `com.anthropic.**` classes.
- Problem reports (`Problems.kt`): crashes and errors are saved with WHERE / WHAT / WHY (likely) / STEPS / STACK. A crash shows a Copy details pop-up on the next start, error dialogs have Copy details, and Settings › Problem reports keeps the last 5. See the repo's CLAUDE.md for the rule that every app gets this.

## v2.26: turning the phone no longer resets screens
- Every activity handles rotation itself (`configChanges`), so a part search, a price check or a half-typed invoice stays put. Tested in `RotationTest`.

## v2.27: several products on one quote, labor, Car button
- After a price check: "✓ Quote now" or "➕ Add anything else". Added products wait on the Parts & prices screen ("On the quote so far", ✕ to take one off, Start over) until Quote now makes one quote with a line per product; their parts costs add up as the job's expenses (`Quoting.kt`).
- From a job: "Add to the quote, then add something else" keeps you on Parts & prices.
- The price check shows the price, **Your labor** (was Markup; still % or $ added, remembered per category) and the buttons first, right after "Use it"; the parts list is under "What's in it".
- Expenses: the Car repair button is now "🔧 Car" (fits on one line).

## v2.28: invoice or quote from a text, invite only
- Sharing a text (or tapping an address) asks **🧾 Invoice** (start the job, navigate, count miles, as before) or **📋 Quote** (a quote, then pick the visit's day and time; no navigation).
- Job screen: **📨 Send visit invite (no quote)** texts/emails only the calendar invite (asks for the visit time first if there isn't one).

## v2.29: Claude searches more stores, lists options, copy link
- Find a new part: Claude looks at Home Depot and Ferguson first, then Menards, Lowe's, Ace and other nearby stores (Crystal Lake area), then online (SupplyHouse, the maker, Amazon...). Up to 12 searches.
- "Best price" / compare / list asks get several options, cheapest first: each has **Use this** (reads today's price), **Copy link** and **Browser** (to order it where you're signed in). A single Home Depot or Ferguson find opens straight away as before.
- The product page has a **Copy link** button too.

## v2.30: scan receipts
- **📷 Scan receipt** (home and Expenses): the camera opens; the photo is kept in Pictures › Sippel Receipts. Then pick the quote/invoice it's for (or "Not for a job").
- With a Claude key, Claude (Haiku, a fraction of a cent) reads the store, date, total and every item (`ReceiptReader.kt`). Without one, type them in.
- Synced to the Google Sheet's **Receipts** tab, and the photo to Google Drive › **Sippel Receipts** (linked in the Photo column). Needs the updated sheet script (Settings › Copy the sheet script, then Deploy › Manage deployments › New version).
- **🔎 Receipts**: search by product ("sharkbite"), dollar amount ("45.99" or "45"), store, job or date; shows the matching item. A receipt's page: photo (tap for full size), change job, read again, and "Add $X to #job's expenses".

## v2.31: parts on order, delivery emails, offering times, undo delete
- When Claude finds a product that ships, its estimated delivery date comes along ("📦 Has to ship: arrives by …" on the price screen, with Change). It's saved on the quote/job as a **part on order** (`Order` in Model.kt).
- Scheduling a visit can't pick a day before the last part arrives. The job screen has **📦 Parts on order**: date, ✓ Here, link, ✕, add one by hand, and a warning if the visit is before the parts.
- **📬 Delivery emails**: every 4 hours (and with "Check email" on the job), the sheet script searches Gmail for shipping/delivery emails from the last 14 days. Claude (Haiku) matches them to open orders and updates status and dates (`Deliveries.kt`). Only emails with shipping words in the subject are read. Only the first phone to ask is allowed (a random key the script keeps).
  - Arrived early → notification and prompt: text the customer to offer an earlier visit.
  - Delayed → prompt with the reason and new date: text the customer about the delay with new times (no earlier than the new date).
- **🕒 Text the customer a few times to pick**: pick several days/times (that day's bookings shown), then one text lists them numbered. Schedule visit then offers "Which time did they pick?"
- **↩ Undo / Recently deleted** (home): deleted jobs, expenses, receipts and trips stay for a week. Tick which to bring back. Their Google Sheet rows aren't taken out until an hour after deleting.
- Needs the updated sheet script (paste, Save, Deploy › Manage deployments › New version, allow Gmail access).

## v2.32: quotes are in Upcoming jobs
- Every quote shows under **Upcoming jobs** (marked 📋 Quote), not in the Jobs list below: scheduled ones by visit day, then quotes with no visit yet ("No visit scheduled yet"), newest first.
- Opening a quote with no visit keeps it a quote. Once it has a visit, opening it from Upcoming still makes it the invoice, as before.

## v2.33: caller in a new invoice/quote, smaller visit picker
- Home: **+ Inv / Quo** (was + New invoice) asks 📋 Quote or 🧾 Invoice. During a call (or up to 30 minutes after), the caller's number goes in, with their name and address from their last job with that number, or their name from your contacts. "Not them" makes a blank one. Needs Phone and Call logs permission (asked the first time). The number is heard when a call rings or starts (`Calls.kt`, `CallWatcher`), so it works from the first call after allowing.
- The visit picker is now one small window (`pickSlot`): the next 3 weeks as a strip of days (dots = bookings that day; 📅 Other day for later), half-hour times 7:00–5:30 as buttons (red = already booked), 🕒 Other time…, and **Already booked**: the coming appointments in your calendar (Settings, Brachaett) and Upcoming jobs, by day (tap a day to jump to it). Used for scheduling a visit and for offering several times.

## v2.34: visit picker with dropdowns, everything on your calendar
- Day and time are dropdowns. The day dropdown shows "· N on calendar" or "· free", and 📅 Other day… is at the end. The time dropdown has half hours from 7:00 AM to 6:00 PM, marks busy ones ("· busy: dentist"), and 🕒 Other time… is at the end. Under them it says whether the chosen time overlaps something. Then tap **Use this time**.
- **Coming up on your calendar** lists everything on the phone's calendars for the coming weeks, personal events included (shown with their calendar's name), plus Upcoming jobs. Tap a day to pick it.

## v2.35: job photos, find a customer
- **📷 Photos** on every job: **Take photo** (the full-size original stays in Pictures › Sippel Jobs) or **From gallery** (several at once). Tap a photo to see it big, add a note ("before", "old tank tag"), share it or delete it. Photos go to Google Drive › **Sippel Job Photos** › "#number name" with the sheet sync (`JobPhotos.kt`). This needs the updated sheet script.
- **🔎 Find a customer or job** (home): search by name, any phone number (last 4 is enough), street, job number, the work ("sump") or notes. Jobs are one customer when they share a name, a phone number **or the same house** (431 Mahogany Drive = 431 mahogany dr.). Old-tracker customers are included (`Customers.kt`).
- A customer's page:
  - Call, Text and Go buttons
  - New quote or New invoice for them
  - Billed, paid and owed totals
  - The next visit
  - Every job (tap to open)
  - All their photos and receipts
  - Other names used at the same house or phone

## v2.36: your Home Depot store, in-stock products only
- **Settings › Parts prices › Set my Home Depot store**: pick your store on the site. When you tap Done, the app reads it from the site's store cookie (e.g. "#1913 Crystal Lake, IL") and shows it in Settings. Prices and stock on the product pages are that store's.
- Claude is told your store. It never picks a discontinued product or one marked "no longer available" or "unavailable". If the part you asked for is discontinued, it finds the current replacement. It prefers products in stock at your store, then the closest store that has them, and says so ("📦 12 in stock at Crystal Lake").
- The app also reads the product page itself:
  - **Use this product** shows the stock at your store. If the item is discontinued or out of stock, you get **Find one in stock** (Claude finds the replacement in stock at your store or the nearest one), **Use it anyway**, or Back.
  - A product saved from before is checked again whenever it's priced. If it's been discontinued or is out at your store, you get the same choices (`Parts.STOCK_SCRIPT`, `Parts.stock`).

## v2.37: priced parts go in the expenses, with tax
- Adding a priced product to a quote (from a job, or with Quote now / Add anything else) also adds what the parts cost **with tax, to the cent**, to the job's **Expenses**. Before, it was rounded up to whole dollars, and from a job only the quote line was added. The price screen says "Parts $X with tax go in the job's expenses." "Only add the parts cost to expenses" is still there for parts that aren't on the quote (`Invoice.addExpense`).

## v2.38 — The phone updates the sheet script

- Settings › Google Sheet shows the sheet script's version and has **⬆ Update the sheet script from the phone**.
  After an app update, a newer script is also sent by itself with the next upload.
- How: the script (version 2 on) keeps code the app sends in its Script properties and runs it in place of its own,
  so no more pasting or "Deploy › New version". Only the phone whose key the sheet saw first can send one
  (same key as the email reader; reset by deleting `appKey` in Project Settings › Script properties).
  A script with a mistake is refused before it's kept; if a kept one fails to start, Settings says so.
- The script names every Google service an update could need, so Google asks for those permissions once, at the
  last manual deploy. One last manual update is needed for sheets running a script from before v2.38.

## v2.39 — Gas & Receipts tab, photos by address, blank quotes not kept, Undo at the bottom

- Gas and receipts go to one sheet tab, **Gas & Receipts**, with a **Category** column (Gas / Receipt) and shared
  columns (Store, Total, Gallons, Price per gallon, Odometer, For job, Items, Notes, Ref, Photo file, Photo).
  Rows already in the old Gas and Receipts tabs move over by themselves (sent again, old rows taken out).
- Receipt photos (Google Drive › Sippel Receipts) are named `2026-12-21 Home Depot $45.67 R-1a2b3c.jpg`; the row's
  **Ref** and **Photo file** columns match the name. Photos already in Drive are renamed (sheet script v3).
- Job photos: Drive › Sippel Job Photos › address › "#job name". Photos already uploaded move there (script v3).
- A new quote or invoice backed out of (or Done) with nothing added isn't saved.
- **↩ Undo** sits at the bottom of home, above Settings, when something was deleted.

## v2.40 — No double-counted expenses, receipt categories, scan flow, picker fix

- **Parts search ↔ receipts cross-check.** Every part the parts search puts in a job's expenses is kept on the job
  (name, product, store, cost with tax). A scanned receipt tagged to the job shows which of those estimates it covers
  (same store; product words on the receipt) and **replaces** them with the receipt's real total, instead of adding on
  top. A part priced after its receipt was counted isn't added again. Retagging or deleting the receipt puts the
  estimates back. Editing a counted receipt's total corrects the expenses by the difference.
- The job screen lists what's in its expenses: estimates, receipts counted, and receipts tagged but not counted yet.
- Sheet: Invoices get **Receipts in expenses** and **Estimates in expenses**; Gas & Receipts rows get **In job expenses**.
- **Receipt categories**: Parts, Gas, Car repair, Tools, Supplies, Other (the Category column). Scanning: Claude reads the
  receipt first and picks the category (and gallons for fuel); only **Parts** asks which job, from a dropdown of open
  quotes first, then invoices, newest at the top. No Claude key, or it can't tell: you pick the category.
- **Visit picker**: the picked day and time show big at the top, and the dropdowns draw their own text (it vanished on
  the phone's spinner style). After 6 PM it starts on tomorrow instead of popping up "Other time".

## v2.41 — Sheet script errors you can read; Gmail/Drive permission check

- When the sheet link answers with Google's error page instead of the script's data, the message (and problem report)
  now says what Google said, e.g. "You do not have permission to call GmailApp.search", with the fix.
- Sheet script v4 (sent by the app automatically): errors come back to the app as data, and its status says whether
  Google lets it use Gmail and Drive. Settings › Google Sheet shows a ⚠ with the steps when it doesn't.
- Fix for "not allowed yet": Apps Script editor › pick `allowAccess` › Run › Review permissions › Allow.
  Deploying a new version doesn't always ask; running a function in the editor always does.

## v2.42 — allowAccess shows in the script editor

- The permission function is now `allowAccess` (Apps Script hides names ending in `_` from the Run list). It touches
  the sheet, Drive and Gmail so one Run asks for all of them. Sheet script v5.

## v2.43 — Log gas off the home screen

- Home: Scan receipt · Expenses, then Parts & prices. Gas is scanned as a receipt (category Gas); typing one in by
  hand is still under Expenses › ⛽ Gas.

## v2.44 — Invoices leave Upcoming jobs

- Upcoming jobs holds quotes only (scheduled ones by visit time, then the rest). Once a job is an invoice it moves to
  Jobs, even with its visit still ahead; its card there shows the visit (📅).

## v2.45 — Summary: revenue, profit, miles, hours, $ per hour

- Expenses › **📊 Summary**, for this/last week, this/last month, this/last year or all time:
  - Money: revenue (invoices, on the day their PDF was made; unpaid part shown), expenses (job expenses, gas, car
    repairs, receipts not already in a job by category, other), profit.
  - Hours from trips (leaving until home or the next job: driving plus time on site); a trip left running counts at
    most 12 h and is flagged. Revenue per hour and profit per hour.
  - Miles driven, average per trip, miles on invoiced jobs.
  - Each invoiced job: revenue − expenses = profit, its hours, $/hr and miles (tap to open).
