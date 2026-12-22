/******************************************************************************
 * Plug-in (auler.gmbh.zugferdxinvoice)                                       *
 * for iDempiere * ERP & CRM Smart Business Solution                          *
 *                                                                            *
 * This plug-in is free software; you can redistribute it and/or modify       *
 * it under the terms of the GNU General Public License as published by       *
 * the Free Software Foundation; either version 2 of the License, or          *
 * (at your option) any later version.                                        *
 *                                                                            *
 * This plug-in is distributed in the hope that it will be useful,            *
 * but WITHOUT ANY WARRANTY; without even the implied warranty of             *
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the              *
 * GNU General Public License for more details.                               *
 * @author Diego Ruiz (BX Service GmbH)                                       *
 *****************************************************************************/
package auler.gmbh.zugferdxinvoice.incoming;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.logging.Level;

import org.adempiere.exceptions.AdempiereException;
import org.compiere.model.MBPartner;
import org.compiere.model.MCurrency;
import org.compiere.model.MDocType;
import org.compiere.model.MInOutLine;
import org.compiere.model.MInvoice;
import org.compiere.model.MInvoiceLine;
import org.compiere.model.MMatchInv;
import org.compiere.model.MOrder;
import org.compiere.model.MOrderLine;
import org.compiere.model.MProduct;
import org.compiere.model.MSysConfig;
import org.compiere.model.MTable;
import org.compiere.model.MUOM;
import org.compiere.model.MUOMConversion;
import org.compiere.model.Query;
import org.compiere.process.DocAction;
import org.compiere.util.CLogger;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Msg;
import org.compiere.util.Util;
import org.mustangproject.Invoice;
import org.mustangproject.Item;
import org.mustangproject.TradeParty;
import org.mustangproject.ZUGFeRD.IZUGFeRDAllowanceCharge;
import org.mustangproject.ZUGFeRD.LineCalculator;
import org.mustangproject.ZUGFeRD.TransactionCalculator;

import auler.gmbh.zugferdxinvoice.utils.FileHelper;

/**
 * Creates a purchase invoice in iDempiere from a received electronic invoice.
 * <ul>
 * <li>Goods invoice (refers to purchase orders): invoice with lines linked to the
 * purchase order lines (and receipt lines). Completed when the grand total matches
 * the electronic invoice and nothing needs review; otherwise left in draft.</li>
 * <li>Cost invoice (no purchase order): header-only draft.</li>
 * <li>Vendor not found: header-only draft with the placeholder business partner.</li>
 * </ul>
 * The file is always stored on the invoice (attachment or archive, see ZUGFERD_FILE_HANDLING).
 */
public class IncomingInvoiceImporter {

	/** Business partner search key used when the vendor can't be found */
	public static final String SYSCONFIG_PLACEHOLDER_BPARTNER = "ZUGFERD_IMPORT_PLACEHOLDER_BPARTNER";
	/** Product search key used for freight that has no purchase order line */
	public static final String SYSCONFIG_FREIGHT_PRODUCT = "ZUGFERD_IMPORT_FREIGHT_PRODUCT";
	/** Product search key used for other invoice items that have no purchase order line */
	public static final String SYSCONFIG_UNMATCHED_PRODUCT = "ZUGFERD_IMPORT_UNMATCHED_PRODUCT";
	/** Allowed difference between the grand totals */
	public static final String SYSCONFIG_TOTAL_TOLERANCE = "ZUGFERD_IMPORT_TOTAL_TOLERANCE";

	/** Column on C_Invoice for the review notes; Description is used when it doesn't exist */
	public static final String COLUMNNAME_IMPORT_NOTE = "ZUGFeRD_ImportNote";

	/** Prefix of the AD_Message keys of the import */
	public static final String MESSAGE_PREFIX = "PAT_EInvImp_";

	/** UN/ECE Rec. 20 codes for a piece, used interchangeably by vendors (iDempiere's Each is EA) */
	private static final List<String> PIECE_UNITS = Arrays.asList("C62", "H87", "EA");

	/** UNTDID 7161 charge reason code for freight */
	private static final String REASONCODE_FREIGHT = "FC";

	private static final CLogger log = CLogger.getCLogger(IncomingInvoiceImporter.class);

	private final Properties ctx;
	private final String trxName;
	private final int AD_Client_ID;
	private final int AD_Org_ID;
	private final int overrideBPartnerID;

	private IncomingEInvoice eInvoice;
	private Invoice xml;
	private MInvoice invoice;
	private final List<String> notes = new ArrayList<>();
	/** Number of important notes at the start of notes */
	private int importantNotes = 0;
	/** Quantity already used in this invoice per order line / receipt line */
	private final Map<Integer, BigDecimal> allocatedOrderQty = new HashMap<>();
	private final Map<Integer, BigDecimal> allocatedReceiptQty = new HashMap<>();
	private int lineNo = 0;

	/**
	 * @param ctx context
	 * @param AD_Org_ID organization of the new invoice
	 * @param overrideBPartnerID vendor to use instead of searching it (0 = search)
	 * @param trxName transaction
	 */
	public IncomingInvoiceImporter(Properties ctx, int AD_Org_ID, int overrideBPartnerID, String trxName) {
		this.ctx = ctx;
		this.trxName = trxName;
		this.AD_Client_ID = Env.getAD_Client_ID(ctx);
		this.AD_Org_ID = AD_Org_ID;
		this.overrideBPartnerID = overrideBPartnerID;
	}

	/** Result of one imported file */
	public static class Result {
		public MInvoice invoice;
		public boolean completed;
		public String summary;
	}

	/**
	 * Import one electronic invoice
	 * @param eInvoice the parsed electronic invoice
	 * @return what was created
	 */
	public Result importInvoice(IncomingEInvoice eInvoice) throws Exception {
		this.eInvoice = eInvoice;
		this.xml = eInvoice.getInvoice();

		if (Util.isEmpty(xml.getNumber(), true))
			throw new AdempiereException(msg("NoInvoiceNo"));
		// The invoice number is stored in POReference and used to find duplicates: it must fit
		int maxLength = MTable.get(ctx, MInvoice.Table_ID).getColumn(MInvoice.COLUMNNAME_POReference).getFieldLength();
		if (xml.getNumber().trim().length() > maxLength)
			throw new AdempiereException(msg("InvoiceNoTooLong", xml.getNumber().trim(), String.valueOf(maxLength),
					Msg.translate(ctx, MInvoice.COLUMNNAME_POReference)));

		// Vendor and referenced purchase orders
		List<MOrder> orders = new ArrayList<>();
		Set<String> orderRefs = eInvoice.getOrderReferences();
		MBPartner bp = findBPartner();
		if (bp == null)
			bp = findBPartnerFromOrders(orderRefs);
		else
			checkOrderBPartner(bp, orderRefs);
		boolean isPlaceholder = false;
		if (bp == null) {
			bp = getPlaceholderBPartner();
			isPlaceholder = true;
			addImportantNote(msg("VendorNotFound", describeSender()));
		} else {
			// Without order reference, the line references (BT-132) may hold the order number
			if (orderRefs.isEmpty())
				orderRefs = eInvoice.getLineReferences();
			for (String ref : orderRefs) {
				MOrder order = findPurchaseOrder(ref, bp.getC_BPartner_ID());
				if (order != null && !containsOrder(orders, order))
					orders.add(order);
			}
		}

		checkDuplicate(bp, isPlaceholder);
		createHeader(bp, orders);

		boolean isGoodsInvoice = !isPlaceholder && !orders.isEmpty() && !eInvoice.isCreditNote();
		if (isGoodsInvoice) {
			createGoodsLines(bp);
			createHeaderChargeLines();
		} else {
			if (eInvoice.isCreditNote())
				addNote(msg("CreditNote"));
			if (!isPlaceholder && !eInvoice.getOrderReferences().isEmpty() && orders.isEmpty())
				addNote(msg("RefsNoOrders", String.join(", ", eInvoice.getOrderReferences())));
			if (Util.isEmpty(xml.getPaymentTermDescription(), true))
				addNote(msg("HeaderOnly", toText(eInvoice.getStatedGrandTotal())));
			else
				addNote(msg("HeaderOnlyPaymentTerm", toText(eInvoice.getStatedGrandTotal()), xml.getPaymentTermDescription().trim()));
		}

		// Store the file on the invoice
		FileHelper.storeFile(invoice, eInvoice.getFileName(), Files.readAllBytes(eInvoice.getFile().toPath()), trxName);

		Result result = new Result();
		result.invoice = invoice;

		if (isGoodsInvoice) {
			invoice.load(trxName);
			BigDecimal difference = invoice.getGrandTotal().subtract(eInvoice.getStatedGrandTotal()).abs();
			if (difference.compareTo(getTolerance()) > 0)
				addImportantNote(msg("TotalDiffers", toText(eInvoice.getStatedGrandTotal()), toText(invoice.getGrandTotal())));

			if (notes.isEmpty()) {
				if (invoice.processIt(DocAction.ACTION_Complete)) {
					result.completed = true;
				} else {
					addImportantNote(msg("CannotComplete", invoice.getProcessMsg()));
				}
			}
		}

		writeNotes();
		invoice.saveEx();

		result.summary = msg(result.completed ? "Completed" : "DraftForReview")
				+ (notes.isEmpty() ? "" : ": " + String.join("; ", notes));
		return result;
	}

	/* ------------------------------------------------------------------ */
	/* Vendor                                                              */
	/* ------------------------------------------------------------------ */

	/**
	 * Find the vendor: the seller identifier (BT-29) against the search key, then the VAT ID,
	 * then the exact name, last our vendor number in BuyerReference (BT-10). BT-10 often holds
	 * the buyer's routing ID or an internal reference, so it is only tried when nothing else matches.
	 */
	private MBPartner findBPartner() {
		if (overrideBPartnerID > 0)
			return MBPartner.get(ctx, overrideBPartnerID);

		TradeParty sender = xml.getSender();
		final String vendorWhere = "AD_Client_ID=? AND IsVendor='Y' AND IsActive='Y' AND ";

		if (sender != null) {
			MBPartner bp = findBPartnerByValue(sender.getID(), vendorWhere);
			if (bp != null)
				return bp;
		} else {
			return findBPartnerByValue(xml.getReferenceNumber(), vendorWhere);
		}

		String vatID = sender.getVATID();
		if (!Util.isEmpty(vatID, true)) {
			// TaxID is stored with or without spaces, compare normalized
			String normalized = normalizeID(vatID);
			int found = -1;
			List<MBPartner> vendors = new Query(ctx, MBPartner.Table_Name, vendorWhere + "TaxID IS NOT NULL", trxName)
					.setParameters(AD_Client_ID).list();
			for (MBPartner vendor : vendors) {
				if (normalized.equals(normalizeID(vendor.getTaxID()))) {
					if (found != -1) { // several vendors with this VAT ID
						found = -1;
						break;
					}
					found = vendor.getC_BPartner_ID();
				}
			}
			if (found > 0)
				return MBPartner.get(ctx, found);
		}

		if (!Util.isEmpty(sender.getName(), true)) {
			int id = getUniqueID("SELECT C_BPartner_ID FROM C_BPartner WHERE " + vendorWhere
					+ "UPPER(TRIM(Name))=?", AD_Client_ID, sender.getName().trim().toUpperCase());
			if (id > 0)
				return MBPartner.get(ctx, id);
		}
		return findBPartnerByValue(xml.getReferenceNumber(), vendorWhere);
	}

	/** Vendor whose search key is the given number, leading zeros ignored */
	private MBPartner findBPartnerByValue(String key, String vendorWhere) {
		if (Util.isEmpty(key, true))
			return null;
		int id = getUniqueID("SELECT C_BPartner_ID FROM C_BPartner WHERE " + vendorWhere
				+ "LTRIM(Value,'0')=?", AD_Client_ID, stripLeadingZeros(key.trim()));
		return id > 0 ? MBPartner.get(ctx, id) : null;
	}

	/**
	 * When the vendor is unknown but the referenced purchase orders all belong to one vendor, use it.
	 * The sender's VAT ID must agree with the vendor's; when it can't be compared, the invoice
	 * is left for review.
	 * @throws AdempiereException when the sender's VAT ID differs from the vendor's
	 */
	private MBPartner findBPartnerFromOrders(Iterable<String> references) {
		int bpartnerID = 0;
		MOrder firstOrder = null;
		for (String ref : references) {
			MOrder order = findPurchaseOrder(ref, 0);
			if (order == null)
				continue;
			if (bpartnerID > 0 && bpartnerID != order.getC_BPartner_ID())
				return null;
			bpartnerID = order.getC_BPartner_ID();
			if (firstOrder == null)
				firstOrder = order;
		}
		if (bpartnerID <= 0)
			return null;

		MBPartner bp = MBPartner.get(ctx, bpartnerID);
		TradeParty sender = xml.getSender();
		String vatID = sender == null ? null : sender.getVATID();
		if (!Util.isEmpty(vatID, true) && !Util.isEmpty(bp.getTaxID(), true)) {
			if (!normalizeID(vatID).equals(normalizeID(bp.getTaxID())))
				throw new AdempiereException(msg("OrderOfOtherVendorVATID", firstOrder.getDocumentNo(), bp.getName(),
						bp.getTaxID(), describeSender()));
		} else {
			addImportantNote(msg("VendorFromOrder", bp.getName(), firstOrder.getDocumentNo(), describeSender()));
		}
		return bp;
	}

	/**
	 * The purchase orders referenced in BT-13 must belong to the vendor of the invoice
	 * @throws AdempiereException when a referenced order exists only for other vendors
	 */
	private void checkOrderBPartner(MBPartner bp, Iterable<String> references) {
		for (String ref : references) {
			List<MOrder> orders = new Query(ctx, MOrder.Table_Name,
					"AD_Client_ID=? AND IsSOTrx='N' AND DocStatus IN ('CO','CL') AND DocumentNo=?", trxName)
					.setParameters(AD_Client_ID, ref.trim())
					.list();
			if (orders.isEmpty())
				continue;
			boolean ofVendor = false;
			for (MOrder order : orders) {
				if (order.getC_BPartner_ID() == bp.getC_BPartner_ID()) {
					ofVendor = true;
					break;
				}
			}
			if (!ofVendor)
				throw new AdempiereException(msg("OrderOfOtherVendor", ref.trim(),
						MBPartner.get(ctx, orders.get(0).getC_BPartner_ID()).getName(), bp.getName()));
		}
	}

	private MBPartner getPlaceholderBPartner() {
		String value = MSysConfig.getValue(SYSCONFIG_PLACEHOLDER_BPARTNER, AD_Client_ID);
		if (Util.isEmpty(value, true))
			throw new AdempiereException(msg("PlaceholderNotSet", describeSender(), SYSCONFIG_PLACEHOLDER_BPARTNER));
		int id = getUniqueID("SELECT C_BPartner_ID FROM C_BPartner WHERE AD_Client_ID=? AND IsActive='Y' AND Value=?",
				AD_Client_ID, value.trim());
		if (id <= 0)
			throw new AdempiereException(msg("PlaceholderNotFound", value.trim(), SYSCONFIG_PLACEHOLDER_BPARTNER));
		return MBPartner.get(ctx, id);
	}

	private String describeSender() {
		TradeParty sender = xml.getSender();
		List<String> parts = new ArrayList<>();
		if (sender != null && !Util.isEmpty(sender.getName(), true))
			parts.add(sender.getName().trim());
		if (sender != null && !Util.isEmpty(sender.getVATID(), true))
			parts.add(msg("SenderVATID", sender.getVATID().trim()));
		if (!Util.isEmpty(xml.getReferenceNumber(), true))
			parts.add(msg("SenderVendorNo", xml.getReferenceNumber().trim()));
		return String.join(", ", parts);
	}

	/* ------------------------------------------------------------------ */
	/* Header                                                              */
	/* ------------------------------------------------------------------ */

	/**
	 * Refuse an invoice number already imported for this vendor. For the placeholder vendor
	 * the same number may come from different unknown vendors: only add a review note.
	 */
	private void checkDuplicate(MBPartner bp, boolean isPlaceholder) {
		int id = DB.getSQLValueEx(trxName, "SELECT MAX(C_Invoice_ID) FROM C_Invoice WHERE AD_Client_ID=? AND IsSOTrx='N'"
				+ " AND C_BPartner_ID=? AND POReference=? AND DocStatus NOT IN ('VO','RE')",
				AD_Client_ID, bp.getC_BPartner_ID(), xml.getNumber().trim());
		if (id > 0) {
			MInvoice existing = new MInvoice(ctx, id, trxName);
			if (isPlaceholder) {
				addImportantNote(msg("DuplicatePlaceholder", xml.getNumber().trim(), existing.getDocumentNo()));
				return;
			}
			throw new AdempiereException(msg("Duplicate", xml.getNumber().trim(), bp.getName(), existing.getDocumentNo()));
		}
	}

	private void createHeader(MBPartner bp, List<MOrder> orders) {
		invoice = new MInvoice(ctx, 0, trxName);
		invoice.setAD_Org_ID(AD_Org_ID);
		invoice.setIsSOTrx(false);
		invoice.setC_DocTypeTarget_ID(eInvoice.isCreditNote() ? MDocType.DOCBASETYPE_APCreditMemo : MDocType.DOCBASETYPE_APInvoice);
		invoice.setBPartner(bp);
		if (xml.getIssueDate() != null) {
			Timestamp date = new Timestamp(xml.getIssueDate().getTime());
			invoice.setDateInvoiced(date);
			invoice.setDateAcct(date);
		}
		if (orders.size() == 1) {
			// Price list, currency, payment term, dimensions... of the order (also sets POReference)
			invoice.setOrder(orders.get(0));
			invoice.setIsSOTrx(false);
		} else if (!orders.isEmpty()) {
			// Several orders: their price list and currency when all have the same
			MOrder first = orders.get(0);
			boolean samePriceList = true;
			boolean samePaymentTerm = true;
			for (MOrder order : orders) {
				samePriceList &= order.getM_PriceList_ID() == first.getM_PriceList_ID()
						&& order.getC_Currency_ID() == first.getC_Currency_ID();
				samePaymentTerm &= order.getC_PaymentTerm_ID() == first.getC_PaymentTerm_ID();
			}
			if (samePriceList) {
				invoice.setM_PriceList_ID(first.getM_PriceList_ID());
				invoice.setIsTaxIncluded(first.isTaxIncluded());
				invoice.setC_Currency_ID(first.getC_Currency_ID());
				invoice.setC_ConversionType_ID(first.getC_ConversionType_ID());
			} else {
				addImportantNote(msg("DifferentPriceLists"));
			}
			if (samePaymentTerm)
				invoice.setC_PaymentTerm_ID(first.getC_PaymentTerm_ID());
		}
		invoice.setPOReference(xml.getNumber().trim());
		invoice.saveEx();

		String currency = xml.getCurrency();
		if (!Util.isEmpty(currency, true)) {
			MCurrency invoiceCurrency = MCurrency.get(invoice.getC_Currency_ID());
			if (!currency.trim().equalsIgnoreCase(invoiceCurrency.getISO_Code()))
				addImportantNote(msg("CurrencyDiffers", currency.trim(), invoiceCurrency.getISO_Code()));
		}
	}

	/* ------------------------------------------------------------------ */
	/* Lines                                                               */
	/* ------------------------------------------------------------------ */

	private void createGoodsLines(MBPartner bp) {
		int itemNo = 0;
		for (Item item : eInvoice.getItems()) {
			itemNo++;
			String itemLabel = msg("Item", Util.isEmpty(item.getId(), true) ? String.valueOf(itemNo) : item.getId().trim());
			BigDecimal qty = item.getQuantity();
			BigDecimal lineNet = getLineNet(item);
			if (qty == null || qty.signum() <= 0) {
				// Returns and corrections (negative quantity) are not matched to receipts
				addNote(qty == null || qty.signum() == 0 ? msg("NoQuantity", itemLabel)
						: msg("NegativeQuantity", itemLabel, toText(qty)));
				createFallbackLine(itemLabel, getProductName(item), lineNet, isFreight(getProductName(item), null));
				continue;
			}
			if (lineNet == null) {
				addNote(msg("NoPrice", itemLabel, describeItem(item)));
				continue;
			}

			MOrderLine orderLine = findOrderLine(itemLabel, item, bp, qty);
			if (orderLine == null) {
				addNote(msg("NoOrderLine", itemLabel, describeItem(item)));
				createFallbackLine(itemLabel, getProductName(item), lineNet, isFreight(getProductName(item), null));
				continue;
			}
			createOrderLinkedLine(itemLabel, item, orderLine, qty, lineNet);
		}
	}

	/**
	 * Find the purchase order line of an invoice item: the order comes from the line or
	 * header reference (or the line reference when there is none), the line from the line
	 * number when it has the invoiced product, else from the product (our product number or
	 * the vendor's) and the open quantity. When the product can't be identified, the line is
	 * only linked by line number or as the only open line, with a review note.
	 */
	private MOrderLine findOrderLine(String itemLabel, Item item, MBPartner bp, BigDecimal qty) {
		String docRef = item.getBuyerOrderReferencedDocumentID();
		String lineRef = item.getBuyerOrderReferencedDocumentLineID();
		String headerRef = xml.getBuyerOrderReferencedDocumentID();

		MOrder order = null;
		boolean lineRefIsOrderNo = false;
		boolean hasOrderRef = false;
		for (String ref : new String[] {docRef, headerRef}) {
			if (Util.isEmpty(ref, true))
				continue;
			hasOrderRef = true;
			if (order == null)
				order = findPurchaseOrder(ref.trim(), bp.getC_BPartner_ID());
		}
		if (!hasOrderRef && !Util.isEmpty(lineRef, true) && !IncomingEInvoice.isLineNumber(lineRef)) {
			order = findPurchaseOrder(lineRef.trim(), bp.getC_BPartner_ID());
			lineRefIsOrderNo = order != null;
		}
		if (order == null)
			return null;

		List<MOrderLine> openLines = new ArrayList<>();
		for (MOrderLine line : order.getLines(true, MOrderLine.COLUMNNAME_Line)) {
			if (line.getM_Product_ID() > 0 && getOpenQty(line).signum() > 0)
				openLines.add(line);
		}
		if (openLines.isEmpty())
			return null;

		int productID = findProduct(item, bp);

		// Line number given by the vendor; vendors may number their own lines, so the
		// line must have the invoiced product when it is known
		if (!lineRefIsOrderNo && !Util.isEmpty(lineRef, true)) {
			try {
				int ref = Integer.parseInt(lineRef.trim());
				for (MOrderLine line : openLines) {
					if (line.getLine() != ref && line.getLine() != ref * 10)
						continue;
					if (productID > 0 && line.getM_Product_ID() != productID)
						continue;
					if (productID <= 0)
						addNote(msg("LinkedByLineNo", itemLabel, describeItem(item), order.getDocumentNo(),
								String.valueOf(line.getLine())));
					return line;
				}
			} catch (NumberFormatException e) {
				// not a line number
			}
		}

		if (productID <= 0) {
			if (openLines.size() == 1) {
				MOrderLine line = openLines.get(0);
				addNote(msg("LinkedToOnlyOpenLine", itemLabel, describeItem(item), String.valueOf(line.getLine()),
						order.getDocumentNo()));
				return line;
			}
			return null;
		}

		// Product
		List<MOrderLine> candidates = new ArrayList<>();
		for (MOrderLine line : openLines) {
			if (line.getM_Product_ID() == productID)
				candidates.add(line);
		}
		if (candidates.isEmpty())
			return null;
		if (candidates.size() == 1)
			return candidates.get(0);

		// Several candidates: the one with the same open quantity
		MProduct product = MProduct.get(ctx, productID);
		for (MOrderLine line : candidates) {
			BigDecimal productQty = toProductQty(getItemUOM(item, line, product), product, qty);
			if (productQty != null && getOpenQty(line).compareTo(productQty) == 0)
				return line;
		}
		return null;
	}

	/** Our product: BuyerAssignedID = search key, or SellerAssignedID = vendor product no. */
	private int findProduct(Item item, MBPartner bp) {
		if (item.getProduct() == null)
			return 0;
		String buyerID = item.getProduct().getBuyerAssignedID();
		if (!Util.isEmpty(buyerID, true)) {
			int id = getUniqueID("SELECT M_Product_ID FROM M_Product WHERE AD_Client_ID=? AND IsActive='Y' AND Value=?",
					AD_Client_ID, buyerID.trim());
			if (id > 0)
				return id;
		}
		String sellerID = item.getProduct().getSellerAssignedID();
		if (!Util.isEmpty(sellerID, true)) {
			int id = getUniqueID("SELECT DISTINCT M_Product_ID FROM M_Product_PO WHERE AD_Client_ID=? AND IsActive='Y'"
					+ " AND C_BPartner_ID=? AND VendorProductNo=?", AD_Client_ID, bp.getC_BPartner_ID(), sellerID.trim());
			if (id > 0)
				return id;
			id = getUniqueID("SELECT DISTINCT M_Product_ID FROM C_BPartner_Product WHERE AD_Client_ID=? AND IsActive='Y'"
					+ " AND C_BPartner_ID=? AND VendorProductNo=?", AD_Client_ID, bp.getC_BPartner_ID(), sellerID.trim());
			if (id > 0)
				return id;
		}
		return 0;
	}

	/**
	 * Invoice line linked to the order line and, when the goods were received, to the receipt line.
	 * Quantity and price come from the electronic invoice: the XML quantity is in the UOM of its unit
	 * code (BT-130), converted to the product UOM (QtyInvoiced) and the order line UOM (QtyEntered).
	 */
	private void createOrderLinkedLine(String itemLabel, Item item, MOrderLine orderLine, BigDecimal qty, BigDecimal lineNet) {
		int productID = orderLine.getM_Product_ID();
		MProduct product = MProduct.get(ctx, productID);
		MUOM productUOM = MUOM.get(product.getC_UOM_ID());

		int itemUOM = getItemUOM(item, orderLine, product);
		BigDecimal productQty = toProductQty(itemUOM, product, qty);
		if (productQty == null || productQty.signum() <= 0) {
			addNote(msg("UnitNotConvertible", itemLabel, getUnitCode(item), product.getValue(), productUOM.getName()));
			itemUOM = product.getC_UOM_ID();
			productQty = qty;
		}

		MInvoiceLine line = new MInvoiceLine(invoice);
		line.setOrderLine(orderLine);

		BigDecimal openQty = getOpenQty(orderLine);
		if (productQty.compareTo(openQty) > 0)
			addNote(msg("QtyExceedsOpenQty", itemLabel, toText(productQty), productUOM.getName(), toText(openQty),
					orderLine.getParent().getDocumentNo(), String.valueOf(orderLine.getLine())));

		MInOutLine receiptLine = findReceiptLine(orderLine, productQty);
		if (receiptLine != null) {
			line.setShipLine(receiptLine);
			allocatedReceiptQty.merge(receiptLine.getM_InOutLine_ID(), productQty, BigDecimal::add);
		} else {
			addNote(msg("NoReceipt", itemLabel, orderLine.getParent().getDocumentNo(), String.valueOf(orderLine.getLine())));
		}
		allocatedOrderQty.merge(orderLine.getC_OrderLine_ID(), productQty, BigDecimal::add);

		// Entered quantity in the order line UOM
		BigDecimal qtyEntered;
		if (line.getC_UOM_ID() == itemUOM)
			qtyEntered = qty;
		else if (line.getC_UOM_ID() == product.getC_UOM_ID())
			qtyEntered = productQty;
		else
			qtyEntered = MUOMConversion.convertProductTo(ctx, productID, line.getC_UOM_ID(), productQty);
		if (qtyEntered == null || qtyEntered.signum() <= 0) {
			addNote(msg("NoUOMConversion", itemLabel, product.getValue()));
			line.setC_UOM_ID(product.getC_UOM_ID());
			qtyEntered = productQty;
		}

		// Prices from the line amount, so they agree with the electronic invoice in both UOMs
		line.setQtyInvoiced(productQty);
		line.setQtyEntered(qtyEntered);
		line.setPriceEntered(lineNet.divide(qtyEntered, 12, RoundingMode.HALF_UP).stripTrailingZeros());
		line.setPriceActual(lineNet.divide(productQty, 12, RoundingMode.HALF_UP).stripTrailingZeros());
		line.setLine(nextLineNo());
		line.saveEx();
	}

	/**
	 * UOM of the item quantity, from its unit code (BT-130): the order line UOM or the product UOM
	 * when it has this UN/CEFACT code, else the only UOM with this code that converts to the product.
	 * The piece codes C62, H87 and EA are taken as the same unit.
	 * @return C_UOM_ID; the product UOM when the item has no unit code; -1 when the unit is not found
	 */
	private int getItemUOM(Item item, MOrderLine orderLine, MProduct product) {
		String code = getUnitCode(item);
		if (code == null)
			return product.getC_UOM_ID();
		if (hasUnitCode(orderLine.getC_UOM_ID(), code))
			return orderLine.getC_UOM_ID();
		if (hasUnitCode(product.getC_UOM_ID(), code))
			return product.getC_UOM_ID();

		List<String> codes = PIECE_UNITS.contains(code) ? PIECE_UNITS : Arrays.asList(code);
		List<Object> params = new ArrayList<>();
		params.add(AD_Client_ID);
		params.addAll(codes);
		int[] ids = DB.getIDsEx(trxName, "SELECT C_UOM_ID FROM C_UOM WHERE AD_Client_ID IN (0,?) AND IsActive='Y' AND UPPER(TRIM(UNCEFACT)) IN ("
				+ String.join(",", Collections.nCopies(codes.size(), "?")) + ")", params.toArray());
		int found = -1;
		for (int id : ids) {
			if (MUOMConversion.getProductRateFrom(ctx, product.getM_Product_ID(), id) == null)
				continue;
			if (found > 0)
				return -1; // several units with this code
			found = id;
		}
		return found;
	}

	private static String getUnitCode(Item item) {
		String code = item.getProduct() == null ? null : item.getProduct().getUnit();
		return Util.isEmpty(code, true) ? null : code.trim().toUpperCase();
	}

	private boolean hasUnitCode(int C_UOM_ID, String code) {
		if (C_UOM_ID <= 0)
			return false;
		String uomCode = MUOM.get(C_UOM_ID).getUNCEFACT();
		if (Util.isEmpty(uomCode, true))
			return false;
		uomCode = uomCode.trim().toUpperCase();
		return uomCode.equals(code) || (PIECE_UNITS.contains(uomCode) && PIECE_UNITS.contains(code));
	}

	/** Quantity in the product UOM; null when the UOM is unknown or has no conversion */
	private BigDecimal toProductQty(int C_UOM_ID, MProduct product, BigDecimal qty) {
		if (C_UOM_ID <= 0)
			return null;
		if (C_UOM_ID == product.getC_UOM_ID())
			return qty;
		return MUOMConversion.convertProductFrom(ctx, product.getM_Product_ID(), C_UOM_ID, qty, product.getUOMPrecision());
	}

	private MInOutLine findReceiptLine(MOrderLine orderLine, BigDecimal qty) {
		String where = "EXISTS (SELECT 1 FROM M_InOut io WHERE io.M_InOut_ID=M_InOutLine.M_InOut_ID AND io.DocStatus IN ('CO','CL'))";
		for (MInOutLine receiptLine : MInOutLine.getOfOrderLine(ctx, orderLine.getC_OrderLine_ID(), where, trxName)) {
			BigDecimal matched = allocatedReceiptQty.getOrDefault(receiptLine.getM_InOutLine_ID(), Env.ZERO);
			for (MMatchInv match : MMatchInv.getInOutLine(ctx, receiptLine.getM_InOutLine_ID(), trxName))
				matched = matched.add(match.getQty());
			matched = matched.add(getQtyInOtherDraftInvoices(MInvoiceLine.COLUMNNAME_M_InOutLine_ID, receiptLine.getM_InOutLine_ID()));
			if (receiptLine.getMovementQty().subtract(matched).compareTo(qty) >= 0)
				return receiptLine;
		}
		return null;
	}

	/** Header charges and allowances (freight, surcharges, discounts) */
	private void createHeaderChargeLines() {
		TransactionCalculator calculator = new TransactionCalculator(xml);
		addAllowanceChargeLines(xml.getZFLogisticsServiceCharges(), calculator, true, true);
		addAllowanceChargeLines(xml.getZFCharges(), calculator, true, false);
		addAllowanceChargeLines(xml.getZFAllowances(), calculator, false, false);
	}

	private void addAllowanceChargeLines(IZUGFeRDAllowanceCharge[] charges, TransactionCalculator calculator,
			boolean isCharge, boolean isLogistics) {
		if (charges == null)
			return;
		for (IZUGFeRDAllowanceCharge charge : charges) {
			BigDecimal amount = charge.getTotalAmount(calculator);
			if (amount == null || amount.signum() == 0)
				continue;
			if (!isCharge)
				amount = amount.negate();
			String reason = Util.isEmpty(charge.getReason(), true) ? msg(isCharge ? "Charge" : "Allowance") : charge.getReason().trim();
			boolean freight = isLogistics || isFreight(reason, charge.getReasonCode());
			// Freight goes to the freight product; other charges and allowances need a review.
			// When the product is missing, createFallbackLine adds the note.
			if (!freight)
				addNote(msg("ChargeNoOrderLine", reason, toText(amount)));
			createFallbackLine(reason, reason, amount, freight);
		}
	}

	/**
	 * Line for an amount without purchase order line, with the freight or "unmatched" product
	 * from the system configurator. Without that product only the review note is written.
	 */
	private void createFallbackLine(String label, String description, BigDecimal amount, boolean freight) {
		if (amount == null || amount.signum() == 0)
			return;
		String sysConfig = freight ? SYSCONFIG_FREIGHT_PRODUCT : SYSCONFIG_UNMATCHED_PRODUCT;
		String value = MSysConfig.getValue(sysConfig, AD_Client_ID);
		int productID = Util.isEmpty(value, true) ? 0
				: getUniqueID("SELECT M_Product_ID FROM M_Product WHERE AD_Client_ID=? AND IsActive='Y' AND Value=?", AD_Client_ID, value.trim());
		if (productID <= 0) {
			addNote(msg("FallbackNotAdded", label, sysConfig));
			return;
		}
		MInvoiceLine line = new MInvoiceLine(invoice);
		line.setM_Product_ID(productID, true);
		line.setQty(Env.ONE);
		line.setPrice(amount);
		line.setDescription(description);
		line.setTax();
		line.setLine(nextLineNo());
		line.saveEx();
	}

	/* ------------------------------------------------------------------ */
	/* Helpers                                                             */
	/* ------------------------------------------------------------------ */

	private MOrder findPurchaseOrder(String documentNo, int C_BPartner_ID) {
		if (Util.isEmpty(documentNo, true))
			return null;
		StringBuilder where = new StringBuilder("AD_Client_ID=? AND IsSOTrx='N' AND DocStatus IN ('CO','CL') AND DocumentNo=?");
		List<Object> params = new ArrayList<>();
		params.add(AD_Client_ID);
		params.add(documentNo.trim());
		if (C_BPartner_ID > 0) {
			where.append(" AND C_BPartner_ID=?");
			params.add(C_BPartner_ID);
		}
		List<MOrder> orders = new Query(ctx, MOrder.Table_Name, where.toString(), trxName)
				.setParameters(params)
				.list();
		return orders.size() == 1 ? orders.get(0) : null;
	}

	/**
	 * Quantity still to invoice: ordered or, when more was received, received, minus invoiced,
	 * minus what other invoices not completed yet and this invoice already use
	 */
	private BigDecimal getOpenQty(MOrderLine line) {
		return line.getQtyOrdered().max(line.getQtyDelivered()).subtract(line.getQtyInvoiced())
				.subtract(getQtyInOtherDraftInvoices(MInvoiceLine.COLUMNNAME_C_OrderLine_ID, line.getC_OrderLine_ID()))
				.subtract(allocatedOrderQty.getOrDefault(line.getC_OrderLine_ID(), Env.ZERO));
	}

	/**
	 * Quantity of other purchase invoices that are not completed yet (QtyInvoiced on the order line
	 * and the invoice matches are only updated on completion)
	 * @param column C_OrderLine_ID or M_InOutLine_ID
	 */
	private BigDecimal getQtyInOtherDraftInvoices(String column, int id) {
		BigDecimal qty = DB.getSQLValueBDEx(trxName, "SELECT COALESCE(SUM(il.QtyInvoiced),0) FROM C_InvoiceLine il"
				+ " INNER JOIN C_Invoice i ON (i.C_Invoice_ID=il.C_Invoice_ID)"
				+ " WHERE il." + column + "=? AND i.IsSOTrx='N' AND i.DocStatus IN ('DR','IP','IN') AND i.C_Invoice_ID<>?",
				id, invoice.getC_Invoice_ID());
		return qty == null ? Env.ZERO : qty;
	}

	/** Net amount of the item; null when it has no quantity */
	private static BigDecimal getLineNet(Item item) {
		if (item.getQuantity() == null || item.getPrice() == null)
			return null;
		return new LineCalculator(item).getItemTotalNetAmount();
	}

	private boolean containsOrder(List<MOrder> orders, MOrder order) {
		for (MOrder o : orders) {
			if (o.getC_Order_ID() == order.getC_Order_ID())
				return true;
		}
		return false;
	}

	private static boolean isFreight(String text, String reasonCode) {
		if (REASONCODE_FREIGHT.equalsIgnoreCase(reasonCode))
			return true;
		if (Util.isEmpty(text, true))
			return false;
		String t = text.toLowerCase();
		return t.contains("fracht") || t.contains("freight") || t.contains("versand") || t.contains("porto") || t.contains("transport");
	}

	private static String getProductName(Item item) {
		return item.getProduct() == null ? null : item.getProduct().getName();
	}

	private String describeItem(Item item) {
		List<String> parts = new ArrayList<>();
		if (item.getProduct() != null) {
			if (!Util.isEmpty(item.getProduct().getBuyerAssignedID(), true))
				parts.add(msg("ItemOurNo", item.getProduct().getBuyerAssignedID().trim()));
			if (!Util.isEmpty(item.getProduct().getSellerAssignedID(), true))
				parts.add(msg("ItemVendorNo", item.getProduct().getSellerAssignedID().trim()));
		}
		if (!Util.isEmpty(item.getBuyerOrderReferencedDocumentID(), true))
			parts.add(msg("ItemOrder", item.getBuyerOrderReferencedDocumentID().trim()));
		if (!Util.isEmpty(item.getBuyerOrderReferencedDocumentLineID(), true))
			parts.add(msg("ItemOrderLineRef", item.getBuyerOrderReferencedDocumentLineID().trim()));
		String qty = toText(item.getQuantity());
		if (getUnitCode(item) != null)
			qty += " " + getUnitCode(item);
		parts.add(msg("ItemQty", qty));
		return String.join(", ", parts);
	}

	/** Number as in the electronic invoice (no locale grouping), "-" for none */
	private static String toText(BigDecimal value) {
		return value == null ? "-" : value.toPlainString();
	}

	private static String stripLeadingZeros(String value) {
		String stripped = value.replaceFirst("^0+", "");
		return stripped.isEmpty() ? "0" : stripped;
	}

	private static String normalizeID(String value) {
		return value.toUpperCase().replaceAll("[^A-Z0-9]", "");
	}

	/** ID of the only row the query returns, -1 when none or several */
	private int getUniqueID(String sql, Object... params) {
		int[] ids = DB.getIDsEx(trxName, sql, params);
		return ids.length == 1 ? ids[0] : -1;
	}

	private BigDecimal getTolerance() {
		String value = MSysConfig.getValue(SYSCONFIG_TOTAL_TOLERANCE, "0.01", AD_Client_ID);
		try {
			return new BigDecimal(value.trim());
		} catch (NumberFormatException e) {
			log.log(Level.WARNING, SYSCONFIG_TOTAL_TOLERANCE + " is not a number: " + value);
			return new BigDecimal("0.01");
		}
	}

	private int nextLineNo() {
		lineNo += 10;
		return lineNo;
	}

	/** Translated text of the AD_Message key PAT_EInvImp_<key> (a MessageFormat pattern) */
	private String msg(String key, Object... args) {
		return getMsg(ctx, key, args);
	}

	/** Translated text of the AD_Message key PAT_EInvImp_<key> (a MessageFormat pattern) */
	public static String getMsg(Properties ctx, String key, Object... args) {
		return Msg.getMsg(ctx, MESSAGE_PREFIX + key, args);
	}

	private void addNote(String note) {
		notes.add(note);
	}

	/** Note that must not be lost when the notes are shortened: kept before the others */
	private void addImportantNote(String note) {
		notes.add(importantNotes++, note);
	}

	/**
	 * Write the review notes to ZUGFeRD_ImportNote, or to the Description when the column doesn't
	 * exist. When they don't fit, write as many whole notes as fit (important ones first) and
	 * store the full text as a file on the invoice.
	 */
	private void writeNotes() {
		if (notes.isEmpty())
			return;
		boolean hasNoteColumn = invoice.get_ColumnIndex(COLUMNNAME_IMPORT_NOTE) >= 0;
		String column = hasNoteColumn ? COLUMNNAME_IMPORT_NOTE : MInvoice.COLUMNNAME_Description;
		String prefix = hasNoteColumn || Util.isEmpty(invoice.getDescription(), true) ? "" : invoice.getDescription() + "\n";
		int maxLength = MTable.get(ctx, MInvoice.Table_ID).getColumn(column).getFieldLength() - prefix.length();

		String text = String.join("\n", notes);
		if (text.length() > maxLength) {
			String fileName = "ImportNotes_" + xml.getNumber().trim().replaceAll("[^A-Za-z0-9._-]", "_") + ".txt";
			FileHelper.storeFile(invoice, fileName, text.getBytes(StandardCharsets.UTF_8), trxName);
			text = shortenNotes(maxLength, fileName);
		}
		invoice.set_ValueOfColumn(column, prefix + text);
	}

	/** Whole notes that fit in maxLength, followed by a hint to the file with all notes */
	private String shortenNotes(int maxLength, String fileName) {
		StringBuilder sb = new StringBuilder();
		for (int i = 0; i < notes.size(); i++) {
			String more = "\n" + msg("MoreNotesInFile", String.valueOf(notes.size() - i), fileName);
			String next = (sb.length() > 0 ? "\n" : "") + notes.get(i);
			if (sb.length() + next.length() + more.length() > maxLength) {
				if (sb.length() == 0) // not even the first note fits: cut it
					sb.append(notes.get(i), 0, Math.max(0, Math.min(notes.get(i).length(), maxLength - more.length())));
				sb.append(more);
				break;
			}
			sb.append(next);
		}
		return sb.length() > maxLength ? sb.substring(0, Math.max(0, maxLength)) : sb.toString();
	}
}
