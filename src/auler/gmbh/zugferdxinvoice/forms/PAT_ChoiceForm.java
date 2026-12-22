/******************************************************************************
 * Plug-in (auler.gmbh.zugferdxinvoice)                                       * 
 * for iDempiere * ERP & CRM Smart Business Solution                          *
 * Copyright (C) 2022  Patric Maßing (Hans Auler GmbH)                        *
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
 *                                                                            *
 * You should have received a copy of the GNU General Public License along    *
 * with this plug-in; If not, see <http://www.gnu.org/licenses/>.             *
 *****************************************************************************/
 
 /**
  * @author Patric Maßing (Hans Auler GmbH)
  * 2024
 */


package auler.gmbh.zugferdxinvoice.forms;

import java.util.ArrayList;
import java.util.List;

import org.adempiere.webui.LayoutUtils;
import org.adempiere.webui.adwindow.ADWindow;
import org.adempiere.webui.adwindow.AbstractADWindowContent;
import org.adempiere.webui.component.Column;
import org.adempiere.webui.component.Columns;
import org.adempiere.webui.component.ConfirmPanel;
import org.adempiere.webui.component.Grid;
import org.adempiere.webui.component.GridFactory;
import org.adempiere.webui.component.Label;
import org.adempiere.webui.component.ListItem;
import org.adempiere.webui.component.Listbox;
import org.adempiere.webui.component.Row;
import org.adempiere.webui.component.Rows;
import org.adempiere.webui.component.Textbox;
import org.adempiere.webui.component.Window;
import org.adempiere.webui.component.ZkCssHelper;
import org.adempiere.webui.event.ValueChangeEvent;
import org.adempiere.webui.event.ValueChangeListener;
import org.adempiere.webui.event.WTableModelEvent;
import org.adempiere.webui.event.WTableModelListener;
import org.adempiere.webui.panel.ADForm;
import org.adempiere.webui.apps.ProcessParameterPanel;
import org.adempiere.webui.panel.IFormController;
import org.adempiere.webui.util.ZKUpdateUtil;
import org.compiere.model.GridTab;
import org.compiere.model.MBank;
import org.compiere.model.MBankAccount;
import org.compiere.model.MInvoice;
import org.compiere.model.MPInstancePara;
import org.compiere.model.MProcess;
import org.compiere.process.ProcessInfo;
import org.compiere.process.ProcessInfoParameter;
import org.compiere.process.ServerProcessCtl;
import org.compiere.util.DB;
import org.compiere.util.Env;
import org.compiere.util.Msg;
import org.zkoss.zk.ui.event.Event;
import org.zkoss.zk.ui.event.EventListener;
import org.zkoss.zk.ui.event.Events;
import org.zkoss.zul.Div;
import org.zkoss.zul.Messagebox;

import auler.gmbh.zugferdxinvoice.process.ZugFerdGenerator;
import auler.gmbh.zugferdxinvoice.utils.FileHelper;




public class PAT_ChoiceForm implements IFormController, EventListener<Event>, 
WTableModelListener, ValueChangeListener {

	private static final int CREATE_OPTION = 0;
	private static final int VIEW_OPTION = 1;
	
	private AbstractADWindowContent panel;
	private Window ZUGFeRDSelect = null;
	private String tTTButton = "PAT_ZUGFeRDXInvoice";
	private ConfirmPanel confirmPanel = new ConfirmPanel(true);
	private GridTab parentTab = null;

	private Listbox selectExportImport = new Listbox();
	private Listbox selectBankAccount = new Listbox();
	private Textbox referenceNumberEditor = new Textbox();
	
	private Row bankSelectorRow = new Row();
	private Row referenceNoRow = new Row();
	private Row fileSourceRow = new Row();
	private Listbox selectFileSource = new Listbox();
	
	private final String PROCESSNAME = "PAT_ZUGFeRD";

	private FileHelper fileHelper;

	/** Parameter panel of the Jasper process of the invoice print format (null if none) */
	private ProcessParameterPanel jasperParameterPanel = null;

	public PAT_ChoiceForm(AbstractADWindowContent panel, ADWindow window, GridTab tab) {

		this.panel = panel;
		this.parentTab = tab;

		fileHelper = new FileHelper(MInvoice.get(parentTab.getRecord_ID()));

		this.show();

	}


	public void show() {

		ZUGFeRDSelect = new Window();

		initJasperParameterPanel();
		ZKUpdateUtil.setWidth(ZUGFeRDSelect, jasperParameterPanel != null ? "450px" : "250px");
		ZUGFeRDSelect.setClosable(true);
		ZUGFeRDSelect.setBorder("normal");
		ZUGFeRDSelect.setStyle("position:absolute");
	
		Div vb = new Div();
		ZkCssHelper.appendStyle(vb, "display: flex; flex-direction: column;");
		ZKUpdateUtil.setWidth(vb, "100%");
		ZUGFeRDSelect.appendChild(vb);
		ZUGFeRDSelect.setSclass("toolbar-popup-window");
		vb.setSclass("toolbar-popup-window-cnt");
		
		Grid grid = GridFactory.newGridLayout();
        
        Columns columns = new Columns();
        Column column = new Column();
        ZKUpdateUtil.setHflex(column, "min");
        columns.appendChild(column);
        column = new Column();
        ZKUpdateUtil.setHflex(column, "1");
        columns.appendChild(column);
        grid.appendChild(columns);
        
        Rows rows = new Rows();
		grid.appendChild(rows);
		Row row1 = new Row();
		rows.appendChild(row1);
		row1.appendChild(new Label(Msg.translate(Env.getCtx(), "Create") + "/" + Msg.translate(Env.getCtx(), "view")));
		selectExportImport.setMold("select");
		selectExportImport.getItems().clear();
		ZKUpdateUtil.setHflex(selectExportImport, "1");
		selectExportImport.appendItem(Msg.translate(Env.getCtx(), "Create") + " ZUGFeRD",0);
		selectExportImport.appendItem(Msg.translate(Env.getCtx(), "view") + " ZUGFeRD",1);	
		row1.appendChild(selectExportImport);
		selectExportImport.addEventListener(Events.ON_SELECT, this);
		
		bankSelectorRow.appendChild(new Label(Msg.translate(Env.getCtx(), "C_Bank_ID")));
		selectBankAccount.setMold("select");
		selectBankAccount.getItems().clear();
		ZKUpdateUtil.setHflex(selectBankAccount, "1");
		String SqlBankAccount = MBank.COLUMNNAME_C_Bank_ID+" IN (SELECT "+ MBank.COLUMNNAME_C_Bank_ID 
				+ " FROM " + MBank.Table_Name 
				+ " b WHERE b.isOwnBank='Y' AND b.AD_Client_ID="
				+ Env.getAD_Client_ID(Env.getCtx()) + ")";

		for (int bankAccountID : MBankAccount.getAllIDs(MBankAccount.Table_Name, SqlBankAccount, null)) {
			selectBankAccount.appendItem(MBankAccount.get(bankAccountID).getName(), MBankAccount.get(bankAccountID).getC_BankAccount_ID());
			if(MBankAccount.get(bankAccountID).isDefault())
				selectBankAccount.selectItem(selectBankAccount.getItemAtIndex(selectBankAccount.getItemCount()-1));
		}
		bankSelectorRow.appendCellChild(selectBankAccount);
		rows.appendChild(bankSelectorRow);
		
		referenceNoRow.appendChild(new Label(Msg.translate(Env.getCtx(), "PAT_ReferenceNo")));
		ZKUpdateUtil.setHflex(referenceNumberEditor, "1");
		referenceNumberEditor.setValue(getDefaultReferenceNo());
		referenceNoRow.appendCellChild(referenceNumberEditor);
		rows.appendChild(referenceNoRow);
		
		fileSourceRow.appendChild(new Label(Msg.translate(Env.getCtx(), "File")));
		selectFileSource.setMold("select");
		selectFileSource.getItems().clear();
		ZKUpdateUtil.setHflex(selectFileSource, "1");
		fileSourceRow.appendCellChild(selectFileSource);
		rows.appendChild(fileSourceRow);
		fileSourceRow.setVisible(false);
		
		vb.appendChild(grid);

		if (jasperParameterPanel != null)
			vb.appendChild(jasperParameterPanel);

		LayoutUtils.addSclass("dialog-footer", confirmPanel);
		confirmPanel.addActionListener(this);
		vb.appendChild(confirmPanel);
		
		LayoutUtils.openPopupWindow(panel.getToolbar().getButton(tTTButton), ZUGFeRDSelect, "after_start");

	}

	/**
	 * Create the parameter panel for the Jasper process of the invoice print format.
	 * The panel is only created if the print format is a Jasper report with parameters.
	 */
	private void initJasperParameterPanel() {
		int jasperProcessID = ZugFerdGenerator.getInvoiceJasperProcessID(MInvoice.get(parentTab.getRecord_ID()));
		if (jasperProcessID <= 0)
			return;

		ProcessInfo jasperPI = new ProcessInfo(MProcess.get(Env.getCtx(), jasperProcessID).getName(), jasperProcessID);
		jasperPI.setRecord_ID(parentTab.getRecord_ID());
		jasperPI.setRecord_UU(parentTab.getRecord_UU());

		ProcessParameterPanel parameterPanel = new ProcessParameterPanel(parentTab.getWindowNo(), parentTab.getTabNo(), jasperPI);
		if (parameterPanel.init())
			jasperParameterPanel = parameterPanel;
		else
			parameterPanel.dispose();
	}

	/**
	 * Read the values of the Jasper parameter panel as process parameters
	 * @return parameters, empty if there is no parameter panel
	 */
	private List<ProcessInfoParameter> getJasperParameters() {
		List<ProcessInfoParameter> list = new ArrayList<ProcessInfoParameter>();
		if (jasperParameterPanel == null)
			return list;

		for (MPInstancePara para : jasperParameterPanel.getParameters()) {
			Object value = para.getP_Date();
			Object valueTo = para.getP_Date_To();
			if (value == null && valueTo == null) {
				// use get_Value: getP_Number() returns 0 instead of null
				value = para.get_Value(MPInstancePara.COLUMNNAME_P_Number);
				valueTo = para.get_Value(MPInstancePara.COLUMNNAME_P_Number_To);
			}
			if (value == null && valueTo == null) {
				value = para.getP_String();
				valueTo = para.getP_String_To();
			}
			list.add(new ProcessInfoParameter(para.getParameterName(), value, valueTo, para.getInfo(), para.getInfo_To()));
		}
		return list;
	}

	private String getDefaultReferenceNo() {
		String defaultReferenceNo = null;
		int C_BPartner_ID = Env.getContextAsInt(Env.getCtx(), parentTab.getWindowNo(),"C_BPartner_ID");
		if (C_BPartner_ID > 0) {
			defaultReferenceNo = DB.getSQLValueString(null, "SELECT PAT_ReferenceNo FROM C_BPartner WHERE C_BPartner_ID=?", C_BPartner_ID);
		}

		return defaultReferenceNo;
	}

	@Override
	public void onEvent(Event event) throws Exception {

		if(event.getTarget().getId().equals(ConfirmPanel.A_CANCEL))
			ZUGFeRDSelect.onClose();

		
		else if(event.getTarget().getId().equals(ConfirmPanel.A_OK)) {
			
			ListItem item = selectExportImport.getSelectedItem();

			if(item.getValue().equals(CREATE_OPTION)) {
				if (!createZUGFeRD())
					return; // keep the popup open, e.g. invalid report parameters
			} else
				viewZUGFeRD();

			ZUGFeRDSelect.onClose();

		} else if (Events.ON_SELECT.equals(event.getName())) { // Change Create/View value
			if (selectExportImport.getSelectedIndex() == CREATE_OPTION) {
				bankSelectorRow.setVisible(true);
				referenceNoRow.setVisible(true);
				fileSourceRow.setVisible(false);
				if (jasperParameterPanel != null)
					jasperParameterPanel.setVisible(true);
			} else if (selectExportImport.getSelectedIndex() == VIEW_OPTION) {
				bankSelectorRow.setVisible(false);
				referenceNoRow.setVisible(false);
				if (jasperParameterPanel != null)
					jasperParameterPanel.setVisible(false);
				populateFileSourceList();
				fileSourceRow.setVisible(true);
			}
		}
	}

	/**
	 * Run the ZUGFeRD process
	 * @return false if the report parameters are not valid (popup stays open)
	 */
	boolean createZUGFeRD() {

		if(IsZUGFeRDCreated()) {
			Messagebox.show(Msg.translate(Env.getCtx(), "PAT_ZugFerdExists"));

			return true;
		}

		// throws WrongValuesException (shown at the fields) if a mandatory parameter is missing
		if (jasperParameterPanel != null && !jasperParameterPanel.validateParameters())
			return false;

		ProcessInfo pi = new ProcessInfo(Msg.translate(Env.getCtx(), "Create") + " ZUGFeRD", MProcess.getProcess_ID(PROCESSNAME, null));
		pi.setRecord_UU(parentTab.getRecord_UU());
		pi.setIsBatch(true);


		ListItem item = selectBankAccount.getSelectedItem();
		Integer bankAccount_ID = (Integer)item.getValue();
		String referenceNo = referenceNumberEditor.getValue();				
		
		ProcessInfoParameter parameterBank = new ProcessInfoParameter("C_Bank_ID", MBankAccount.get(bankAccount_ID).getC_Bank_ID(), null, null, null);
		ProcessInfoParameter parameterBankAccount = new ProcessInfoParameter("C_BankAccount_ID", MBankAccount.get(bankAccount_ID).getC_BankAccount_ID(), null, null, null);
		ProcessInfoParameter parameterReferenceNo = new ProcessInfoParameter("PAT_ReferenceNo", referenceNo, null, null, null);
		
		List<ProcessInfoParameter> paraZUGFeRD = new ArrayList<ProcessInfoParameter>();
		paraZUGFeRD.add(parameterBank);
		paraZUGFeRD.add(parameterBankAccount);
		paraZUGFeRD.add(parameterReferenceNo);
		// parameters of the Jasper invoice report, passed on by the ZUGFeRD process
		paraZUGFeRD.addAll(getJasperParameters());

		pi.setParameter(paraZUGFeRD.toArray(new ProcessInfoParameter[0]));
		pi.setRecord_ID(parentTab.getRecord_ID());

		ServerProcessCtl.process(pi, null);
		pi.getLogs();
		
		
		if(pi.getSummary() == null)
			Messagebox.show(Msg.translate(Env.getCtx(), "PAT_ZugFerdCreated"));
		else
			Messagebox.show(pi.getSummary());
		
		parentTab.dataRefresh();

		return true;
	}

	
	boolean IsZUGFeRDCreated() {
		if (FileHelper.isFileForAttachment())
			return fileHelper.getDefaultAttachmentFile() != null;
		else 
			return fileHelper.isDefaultArchiveFileCreated();
	}
	
	
	void viewZUGFeRD() {
		
		if (selectFileSource.getSelectedItem() != null) {
			new PAT_Visualize_InvoiceX_Form(panel, parentTab, fileHelper, selectFileSource.getSelectedIndex());
			
		} else
			Messagebox.show(Msg.translate(Env.getCtx(), "PAT_NoFiles"));

	}
	
	private void populateFileSourceList() {
		if (selectFileSource.getItems().isEmpty()) {
			if (fileHelper.getFiles().isEmpty()) {
				fileHelper.addAttachmentFiles();
				fileHelper.addArchivedFiles();
			}
			
			for (int i = 0; i < fileHelper.getFiles().size() ; i++) {
				selectFileSource.appendItem(fileHelper.getFiles().get(i).getName(), i);
			}
		}
	}
	
	@Override
	public void valueChange(ValueChangeEvent evt) {
		// TODO Auto-generated method stub
		
	}


	@Override
	public void tableChanged(WTableModelEvent event) {
		// TODO Auto-generated method stub
		
	}


	@Override
	public ADForm getForm() {
		// TODO Auto-generated method stub
		return null;
	}

}

