# Sippel Invoice

Android version of the invoicing tool at sippelplumbing.com/invoicing-tool/.

- Same form as the web page: Quote/Invoice, customer, job description, payment, four items with
  prices, total, expenses, mileage.
- **Make PDF** sends the form to `topdf.php` exactly like the web page, so the Google Sheet still
  updates. The PDF that comes back is saved to **Downloads › Sippel Invoices** on the phone, then
  **Send to customer** opens the share sheet (Messages, Gmail, …) with the PDF attached.
- **Use my location** fills in the street, city, state and zip and the one-way mileage to the shop
  (Geoapify, the same service the web page uses).
- Fixes over the web page: the total keeps cents (the web page dropped them) and mileage comes
  back in miles (a stray character in the web page's request made it meters).
- The form is kept as a draft if you leave the app; **Clear form** starts over.

Build: `./gradlew testDebugUnitTest assembleDebug` (needs `local.properties` with `sdk.dir`).
