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
 *****************************************************************************/
package auler.gmbh.zugferdxinvoice.process;

import java.io.File;

import org.adempiere.exceptions.AdempiereException;
import org.compiere.model.MBPartner;
import org.compiere.model.MInvoice;
import org.compiere.model.MSysConfig;
import org.compiere.process.ProcessInfoParameter;
import org.compiere.process.SvrProcess;
import org.compiere.util.Env;
import org.compiere.util.Util;

import auler.gmbh.zugferdxinvoice.incoming.IncomingEInvoice;
import auler.gmbh.zugferdxinvoice.incoming.IncomingInvoiceImporter;

/**
 * Import incoming e-invoice: creates a purchase invoice from a received
 * ZUGFeRD / Factur-X PDF or XRechnung XML file.
 * <p>
 * Parameters:
 * <ul>
 * <li>FileName: the uploaded PDF or XML file (mandatory)</li>
 * <li>AD_Org_ID: organization of the new invoice (defaults to the login organization)</li>
 * <li>C_BPartner_ID: vendor, to skip the vendor search (optional)</li>
 * </ul>
 */
public class ImportIncomingEInvoice extends SvrProcess {

	private String p_FileName;
	private int p_AD_Org_ID;
	private int p_C_BPartner_ID;

	@Override
	protected void prepare() {
		for (ProcessInfoParameter para : getParameter()) {
			String name = para.getParameterName();
			if (para.getParameter() == null)
				continue;
			switch (name) {
			case "FileName":
				p_FileName = para.getParameterAsString();
				break;
			case "AD_Org_ID":
				p_AD_Org_ID = para.getParameterAsInt();
				break;
			case "C_BPartner_ID":
				p_C_BPartner_ID = para.getParameterAsInt();
				break;
			default:
				log.severe("Unknown parameter: " + name);
			}
		}
		if (p_AD_Org_ID <= 0)
			p_AD_Org_ID = Env.getAD_Org_ID(getCtx());
	}

	@Override
	protected String doIt() throws Exception {
		if (Util.isEmpty(p_FileName, true))
			throw new AdempiereException(IncomingInvoiceImporter.getMsg(getCtx(), "SelectFile"));
		if (p_AD_Org_ID <= 0)
			throw new AdempiereException(IncomingInvoiceImporter.getMsg(getCtx(), "SelectOrganization"));

		File file = new File(p_FileName);
		String fileName = getOriginalFileName(file);

		IncomingEInvoice eInvoice = IncomingEInvoice.read(file, fileName);
		IncomingInvoiceImporter importer = new IncomingInvoiceImporter(getCtx(), p_AD_Org_ID, p_C_BPartner_ID, get_TrxName());
		IncomingInvoiceImporter.Result result = importer.importInvoice(eInvoice);

		MInvoice invoice = result.invoice;
		MBPartner bPartner = MBPartner.get(getCtx(), invoice.getC_BPartner_ID());
		String msg = invoice.getDocumentNo() + " (" + bPartner.getName() + ", " + invoice.getPOReference()
				+ "): " + result.summary;
		addBufferLog(invoice.getC_Invoice_ID(), invoice.getDateInvoiced(), invoice.getGrandTotal(), msg,
				MInvoice.Table_ID, invoice.getC_Invoice_ID());
		return "@C_Invoice_ID@ " + IncomingInvoiceImporter.getMsg(getCtx(), result.completed ? "ResultCompleted" : "ResultDraft",
				invoice.getDocumentNo());
	}

	/**
	 * An uploaded file is stored as a temporary file named prefix + random + "_" + original name
	 * (see WFilenameEditor); give back the original name.
	 */
	private String getOriginalFileName(File file) {
		String name = file.getName();
		String prefix = MSysConfig.getValue(MSysConfig.UPLOAD_TEMP_FILENAME_PREFIX, "idempiere", Env.getAD_Client_ID(getCtx()));
		int separator = name.indexOf('_');
		if (name.startsWith(prefix) && separator > 0 && separator < name.length() - 1)
			return name.substring(separator + 1);
		return name;
	}
}
