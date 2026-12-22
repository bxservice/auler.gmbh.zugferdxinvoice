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

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.xpath.XPath;
import javax.xml.xpath.XPathFactory;

import org.adempiere.exceptions.AdempiereException;
import org.compiere.util.Env;
import org.compiere.util.Util;
import org.mustangproject.Invoice;
import org.mustangproject.Item;
import org.mustangproject.ZUGFeRD.IZUGFeRDExportableItem;
import org.mustangproject.ZUGFeRD.TransactionCalculator;
import org.mustangproject.ZUGFeRD.ZUGFeRDInvoiceImporter;
import org.w3c.dom.Document;

import auler.gmbh.zugferdxinvoice.utils.FileHelper;

/**
 * A received electronic invoice (ZUGFeRD / Factur-X PDF or XRechnung XML),
 * parsed with the Mustang library.
 */
public class IncomingEInvoice {

	/** EN16931 / UNTDID 1001 document type code of a credit note */
	public static final String TYPECODE_CREDITNOTE = "381";

	/**
	 * UNTDID 1001 credit note codes allowed by EN16931 (BR-CL-01, UBL CreditNoteTypeCode):
	 * credit note related to goods or services, to financial adjustments, self billed,
	 * consolidated, price variation, delcredere, credit note, factored, OCR payment,
	 * reimbursement and forwarder's credit note
	 */
	public static final Set<String> CREDITNOTE_TYPECODES = Collections.unmodifiableSet(new HashSet<>(Arrays.asList(
			"81", "83", "261", "262", "296", "308", TYPECODE_CREDITNOTE, "396", "420", "458", "532")));

	/** A plain number of up to 4 digits: an order line number, not an order number */
	private static final Pattern LINE_NUMBER = Pattern.compile("\\d{1,4}");

	private final File file;
	private final String fileName;
	private final Invoice invoice;
	private final byte[] rawXML;
	private final BigDecimal statedGrandTotal;

	private IncomingEInvoice(File file, String fileName, Invoice invoice, byte[] rawXML) {
		this.file = file;
		this.fileName = fileName;
		this.invoice = invoice;
		this.rawXML = rawXML;
		this.statedGrandTotal = readStatedGrandTotal();
	}

	/**
	 * Read an electronic invoice from a PDF with embedded XML or from an XML file
	 * @param file the file to read
	 * @param fileName the original file name (an uploaded file has a temporary name)
	 * @return the parsed invoice
	 * @throws AdempiereException when the file holds no electronic invoice
	 */
	public static IncomingEInvoice read(File file, String fileName) {
		if (file == null || !file.exists())
			throw new AdempiereException(msg("FileNotFound", fileName));

		try {
			ZUGFeRDInvoiceImporter importer;
			byte[] xml;
			if (FileHelper.isXMLByExtension(fileName)) {
				// Pass the bytes: the XML parser detects the encoding (declaration, BOM)
				xml = Files.readAllBytes(file.toPath());
				importer = new ZUGFeRDInvoiceImporter();
				importer.setRawXML(xml);
			} else if (FileHelper.isPDFByExtension(fileName)) {
				importer = new ZUGFeRDInvoiceImporter(file.getPath());
				if (!importer.hasXMLFileAttachment())
					throw new AdempiereException(msg("NotAnEInvoice", fileName));
				// Mustang has already decoded the embedded XML
				xml = importer.getUTF8().replaceFirst("^\\uFEFF", "").replaceFirst("encoding=\"[^\"]*\"", "encoding=\"UTF-8\"").getBytes(StandardCharsets.UTF_8);
			} else {
				throw new AdempiereException(msg("UnsupportedFileType", fileName));
			}
			importer.doIgnoreCalculationErrors();
			Invoice invoice = importer.extractInvoice();
			return new IncomingEInvoice(file, fileName, invoice, xml);
		} catch (AdempiereException e) {
			throw e;
		} catch (IOException e) {
			throw new AdempiereException(msg("CannotReadFile", fileName, e.getLocalizedMessage()), e);
		} catch (Exception e) {
			throw new AdempiereException(msg("CannotParse", fileName, e.getLocalizedMessage()), e);
		}
	}

	/**
	 * Grand total as stated in the XML (BT-112). Falls back to the total that
	 * Mustang calculates from the lines when the XML can't be queried.
	 */
	private BigDecimal readStatedGrandTotal() {
		String value = null;
		try {
			DocumentBuilderFactory dbf = DocumentBuilderFactory.newInstance();
			dbf.setNamespaceAware(true);
			dbf.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
			Document doc = dbf.newDocumentBuilder().parse(new ByteArrayInputStream(rawXML));
			XPath xpath = XPathFactory.newInstance().newXPath();
			// CII (ZUGFeRD / Factur-X / XRechnung CII)
			value = xpath.evaluate("(//*[local-name()='SpecifiedTradeSettlementHeaderMonetarySummation']/*[local-name()='GrandTotalAmount'])[1]", doc);
			// UBL (XRechnung UBL)
			if (Util.isEmpty(value, true))
				value = xpath.evaluate("(//*[local-name()='LegalMonetaryTotal']/*[local-name()='TaxInclusiveAmount'])[1]", doc);
		} catch (Exception e) {
			value = null;
		}
		if (!Util.isEmpty(value, true)) {
			try {
				return new BigDecimal(value.trim());
			} catch (NumberFormatException e) {
				// use the calculated total
			}
		}
		return new TransactionCalculator(invoice).getGrandTotal();
	}

	/**
	 * Purchase order numbers the invoice refers to (BT-13 in the header and the order
	 * document IDs of the lines). Every value is a candidate, to be checked against the
	 * purchase orders.
	 */
	public Set<String> getOrderReferences() {
		Set<String> refs = new LinkedHashSet<>();
		addIfNotEmpty(refs, invoice.getBuyerOrderReferencedDocumentID());
		for (Item item : getItems())
			addIfNotEmpty(refs, item.getBuyerOrderReferencedDocumentID());
		return refs;
	}

	/**
	 * Order line references of the lines (BT-132). Usually line numbers ("1", "10"), but
	 * some vendors put the order number here instead of BT-13: use them as order numbers
	 * only when there is no order reference and the vendor is known.
	 * Plain line numbers (see {@link #isLineNumber(String)}) are left out.
	 */
	public Set<String> getLineReferences() {
		Set<String> refs = new LinkedHashSet<>();
		for (Item item : getItems()) {
			String ref = item.getBuyerOrderReferencedDocumentLineID();
			if (!isLineNumber(ref))
				addIfNotEmpty(refs, ref);
		}
		return refs;
	}

	/**
	 * A line reference (BT-132) that is a plain number of up to 4 digits ("1", "10", "0020")
	 * is a line number and must never be taken as a purchase order number
	 */
	public static boolean isLineNumber(String lineRef) {
		return !Util.isEmpty(lineRef, true) && LINE_NUMBER.matcher(lineRef.trim()).matches();
	}

	private static String msg(String key, Object... args) {
		return IncomingInvoiceImporter.getMsg(Env.getCtx(), key, args);
	}

	private static void addIfNotEmpty(Set<String> set, String value) {
		if (!Util.isEmpty(value, true))
			set.add(value.trim());
	}

	public List<Item> getItems() {
		List<Item> items = new ArrayList<>();
		IZUGFeRDExportableItem[] zfItems = invoice.getZFItems();
		if (zfItems != null) {
			for (IZUGFeRDExportableItem zfItem : zfItems) {
				if (zfItem instanceof Item)
					items.add((Item) zfItem);
			}
		}
		return items;
	}

	public boolean isCreditNote() {
		String code = invoice.getDocumentCode();
		return code != null && CREDITNOTE_TYPECODES.contains(code.trim());
	}

	public File getFile() {
		return file;
	}

	public String getFileName() {
		return fileName;
	}

	public Invoice getInvoice() {
		return invoice;
	}

	public BigDecimal getStatedGrandTotal() {
		return statedGrandTotal;
	}
}
