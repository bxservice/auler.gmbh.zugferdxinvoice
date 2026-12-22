# ReadMe #

**Plugin-Name:** ZugferdXInvoice for iDempiere (auler.gmbh.zugferdxinvoice)

**Status:** Testing

**Licence:** GPLv2

**Author:** Patric Massing (Hans Auler GmbH), Germany, p.massing(at)auler.gmbh

**Date:** 2022

**Environment:** iDempiere 11



**This Plug-in is distributed in the hope that it will be useful,
but WITHOUT ANY WARRANTY; without even the implied warranty of
MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
GNU General Public License for more details.**



**Description**
Provides a process in iDempiere to create or View a ZUGFeRD/X-Invoice PDF-file
attached to Invoice.


Detailed Dokumentation is on [iDempiere Wiki](https://wiki.idempiere.org/en/Plugin:_ZUGFeRDXInvoice)





**Import of incoming e-invoices**

Process `auler.gmbh.zugferdxinvoice.process.ImportIncomingEInvoice` creates a purchase invoice from a received
ZUGFeRD/Factur-X PDF or XRechnung XML (a PDF without XML is rejected). Parameters: `FileName` (File Name, mandatory),
`AD_Org_ID` (optional), `C_BPartner_ID` (optional, skips the vendor search).

- Vendor: seller ID against the search key (leading zeros ignored), then VAT ID, then exact name, then BuyerReference
  against the search key, then the vendor of the referenced purchase orders. Not found: placeholder business partner.
  Line references (BT-132) are used as order numbers only when the vendor is known and there is no order reference.
- Goods invoice (purchase order numbers in the header or the lines): lines linked to the order lines and, when received,
  the receipt lines; quantity and price from the e-invoice. The quantity is taken in the UOM whose UN/CEFACT code
  (C_UOM.UNCEFACT) is the unit code of the item (C62, H87 and EA count as the same piece unit) and converted to the
  product and order line UOM; an unknown unit or a missing conversion needs review. Quantities in other invoices not completed yet count as
  already invoiced. Freight goes to the freight product; other charges, allowances, items with no or negative quantity
  and items whose product can't be identified need review. Completed when the grand total matches (tolerance) and
  nothing needs review, otherwise left in draft.
- Cost invoice (no purchase order) or unknown vendor: header-only draft.
- The vendor invoice number goes to POReference; an invoice already imported is refused (for the placeholder
  vendor only a review note is added, as different unknown vendors may use the same number).
- The file is stored as attachment or in the archive (`ZUGFERD_FILE_HANDLING`).
- Review notes go to the column `ZUGFeRD_ImportNote` on C_Invoice (Description when the column doesn't exist).
  When they are too long for the column, the most important ones are written first and the full text is stored
  as `ImportNotes_<invoice no>.txt` next to the e-invoice file.

System configurators:

| Name | Value |
|---|---|
| ZUGFERD_IMPORT_PLACEHOLDER_BPARTNER | Search key of the placeholder vendor (needs a location) |
| ZUGFERD_IMPORT_FREIGHT_PRODUCT | Search key of the product for freight without order line |
| ZUGFERD_IMPORT_UNMATCHED_PRODUCT | Search key of the product for other items without order line |
| ZUGFERD_IMPORT_TOTAL_TOLERANCE | Allowed difference of the grand totals, default 0.01 |
