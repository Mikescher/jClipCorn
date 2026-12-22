package de.jClipCorn.gui.frames.moveTargetDialog;

import com.jgoodies.forms.factories.CC;
import com.jgoodies.forms.layout.FormLayout;
import de.jClipCorn.database.CCMovieList;
import de.jClipCorn.database.databaseElement.CCEpisode;
import de.jClipCorn.database.databaseElement.CCSeason;
import de.jClipCorn.database.databaseElement.CCSeries;
import de.jClipCorn.gui.guiComponents.HFixListCellRenderer;
import de.jClipCorn.gui.guiComponents.JCCDialog;
import de.jClipCorn.gui.localization.LocaleBundle;
import de.jClipCorn.util.adapter.DocumentLambdaAdapter;
import de.jClipCorn.util.helper.DialogHelper;
import de.jClipCorn.util.stream.CCStreams;

import javax.swing.*;
import java.awt.*;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.List;

/**
 * Moves either seasons into another series, or episodes into another season.
 */
public class MoveTargetDialog extends JCCDialog
{
	private final CCSeries sourceSeries;
	private final List<CCSeason> seasons;   // empty when moving episodes
	private final List<CCEpisode> episodes; // empty when moving seasons

	private final Runnable onMoved;

	public static void showForSeasons(Component owner, CCSeries source, List<CCSeason> seasons, Runnable onMoved)
	{
		new MoveTargetDialog(owner, source.getMovieList(), source, seasons, List.of(), onMoved).setVisible(true);
	}

	public static void showForEpisodes(Component owner, CCSeason source, List<CCEpisode> episodes, Runnable onMoved)
	{
		new MoveTargetDialog(owner, source.getMovieList(), source.getSeries(), List.of(), episodes, onMoved).setVisible(true);
	}

	private MoveTargetDialog(Component owner, CCMovieList ml, CCSeries sourceSeries, List<CCSeason> seasons, List<CCEpisode> episodes, Runnable onMoved)
	{
		super(ml, owner instanceof Window w ? w : SwingUtilities.getWindowAncestor(owner));

		this.sourceSeries = sourceSeries;
		this.seasons      = seasons;
		this.episodes     = episodes;
		this.onMoved      = onMoved;

		initComponents();
		postInit();

		setLocationRelativeTo(owner);
	}

	private boolean isEpisodeMode()
	{
		return !episodes.isEmpty();
	}

	private void postInit()
	{
		ccprops().PROP_FSIZE_MOVETARGETDIALOG.applyOrSkip(this);

		if (isEpisodeMode()) {
			setTitle(LocaleBundle.getString("MoveTargetDialog.title_episodes")); //$NON-NLS-1$
			lblInfo.setText(LocaleBundle.getFormattedString("MoveTargetDialog.lblInfo.text_episodes", episodes.size(), episodes.get(0).getSeason().getQualifiedTitle())); //$NON-NLS-1$
		} else {
			setTitle(LocaleBundle.getString("MoveTargetDialog.title_seasons")); //$NON-NLS-1$
			lblInfo.setText(LocaleBundle.getFormattedString("MoveTargetDialog.lblInfo.text_seasons", seasons.size(), sourceSeries.getTitle())); //$NON-NLS-1$

			pnlLists.removeAll();
			pnlLists.add(scrlSeries, CC.xywh(1, 1, 3, 1, CC.FILL, CC.FILL));
		}

		lsSeries.setCellRenderer(new HFixListCellRenderer());
		lsSeasons.setCellRenderer(new HFixListCellRenderer());

		edFilter.getDocument().addDocumentListener(new DocumentLambdaAdapter(this::updateSeriesList));

		getRootPane().setDefaultButton(btnOkay);

		updateSeriesList();

		if (isEpisodeMode()) lsSeries.setSelectedValue(sourceSeries, true);
	}

	private void updateSeriesList()
	{
		CCSeries selected = lsSeries.getSelectedValue();
		String filter = edFilter.getText().trim().toLowerCase();

		var model = new DefaultListModel<CCSeries>();
		for (CCSeries s : movielist.iteratorSeriesSorted()) {
			if (!isEpisodeMode() && s == sourceSeries) continue;
			if (!s.getTitle().toLowerCase().contains(filter)) continue;
			model.addElement(s);
		}
		lsSeries.setModel(model);

		if (selected != null) lsSeries.setSelectedValue(selected, true);
		if (lsSeries.isSelectionEmpty() && model.size() == 1) lsSeries.setSelectedIndex(0);

		onSeriesSelected();
	}

	private void onSeriesSelected()
	{
		var model = new DefaultListModel<CCSeason>();

		CCSeries series = lsSeries.getSelectedValue();
		if (isEpisodeMode() && series != null) {
			for (CCSeason s : series.getSeasonsSorted()) {
				if (s != episodes.get(0).getSeason()) model.addElement(s);
			}
		}

		lsSeasons.setModel(model);
		if (model.size() == 1) lsSeasons.setSelectedIndex(0);

		updateOkayButton();
	}

	private void updateOkayButton()
	{
		btnOkay.setEnabled(isEpisodeMode() ? !lsSeasons.isSelectionEmpty() : !lsSeries.isSelectionEmpty());
	}

	private void onListClicked(MouseEvent e)
	{
		if (e.getClickCount() != 2 || e.getButton() != MouseEvent.BUTTON1) return;
		if (isEpisodeMode() && e.getSource() == lsSeries) return;

		if (btnOkay.isEnabled()) onOkay();
	}

	private void onOkay()
	{
		boolean done = isEpisodeMode() ? moveEpisodes(lsSeasons.getSelectedValue()) : moveSeasons(lsSeries.getSelectedValue());
		if (!done) return;

		dispose();
		onMoved.run();
	}

	private boolean moveEpisodes(CCSeason target)
	{
		if (target == null) return false;

		String conflicts = CCStreams.iterate(episodes)
				.map(CCEpisode::getEpisodeNumber)
				.filter(n -> target.getEpisodeByNumber(n) != null)
				.stringjoin(String::valueOf, ", "); //$NON-NLS-1$

		if (!conflicts.isEmpty() && !DialogHelper.showLocaleFormattedYesNo(this, "MoveTargetDialog.dlgEpisodeConflict", target.getQualifiedTitle(), conflicts)) return false; //$NON-NLS-1$

		movielist.moveEpisodes(episodes, target);
		return true;
	}

	private boolean moveSeasons(CCSeries target)
	{
		if (target == null) return false;

		String conflicts = CCStreams.iterate(seasons)
				.map(CCSeason::getTitle)
				.filter(t -> target.iteratorSeasons().any(s -> s.getTitle().equals(t)))
				.stringjoin(t -> t, ", "); //$NON-NLS-1$

		if (!conflicts.isEmpty() && !DialogHelper.showLocaleFormattedYesNo(this, "MoveTargetDialog.dlgSeasonConflict", target.getTitle(), conflicts)) return false; //$NON-NLS-1$

		for (CCSeason s : seasons) {
			if (!movielist.moveSeason(s, target)) break;
		}
		return true;
	}

	private void onCancel()
	{
		dispose();
	}

	private void initComponents() {
		// JFormDesigner - Component initialization - DO NOT MODIFY  //GEN-BEGIN:initComponents
		lblInfo = new JLabel();
		lblHint = new JLabel();
		lblFilter = new JLabel();
		edFilter = new JTextField();
		pnlLists = new JPanel();
		scrlSeries = new JScrollPane();
		lsSeries = new JList<>();
		scrlSeasons = new JScrollPane();
		lsSeasons = new JList<>();
		pnlButtons = new JPanel();
		btnOkay = new JButton();
		btnCancel = new JButton();

		//======== this ========
		setTitle("<dynamic>");
		setDefaultCloseOperation(WindowConstants.DISPOSE_ON_CLOSE);
		setModal(true);
		Container contentPane = getContentPane();
		contentPane.setLayout(new FormLayout(
			"$ugap, default, $lcgap, 0dlu:grow, $ugap",
			"$ugap, default, $lgap, default, $ugap, default, $lgap, 0dlu:grow, $ugap, default, $ugap"));

		//---- lblInfo ----
		lblInfo.setText("<dynamic>");
		contentPane.add(lblInfo, CC.xywh(2, 2, 3, 1));

		//---- lblHint ----
		lblHint.setText(LocaleBundle.getString("MoveTargetDialog.lblHint.text"));
		contentPane.add(lblHint, CC.xywh(2, 4, 3, 1));

		//---- lblFilter ----
		lblFilter.setText(LocaleBundle.getString("MoveTargetDialog.lblFilter.text"));
		contentPane.add(lblFilter, CC.xy(2, 6));
		contentPane.add(edFilter, CC.xy(4, 6));

		//======== pnlLists ========
		{
			pnlLists.setLayout(new FormLayout(
				"0dlu:grow, $lcgap, 0dlu:grow",
				"0dlu:grow"));

			//======== scrlSeries ========
			{

				//---- lsSeries ----
				lsSeries.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
				lsSeries.addListSelectionListener(e -> onSeriesSelected());
				lsSeries.addMouseListener(new MouseAdapter() {
					@Override
					public void mouseClicked(MouseEvent e) {
						onListClicked(e);
					}
				});
				scrlSeries.setViewportView(lsSeries);
			}
			pnlLists.add(scrlSeries, CC.xy(1, 1, CC.FILL, CC.FILL));

			//======== scrlSeasons ========
			{

				//---- lsSeasons ----
				lsSeasons.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
				lsSeasons.addListSelectionListener(e -> updateOkayButton());
				lsSeasons.addMouseListener(new MouseAdapter() {
					@Override
					public void mouseClicked(MouseEvent e) {
						onListClicked(e);
					}
				});
				scrlSeasons.setViewportView(lsSeasons);
			}
			pnlLists.add(scrlSeasons, CC.xy(3, 1, CC.FILL, CC.FILL));
		}
		contentPane.add(pnlLists, CC.xywh(2, 8, 3, 1, CC.FILL, CC.FILL));

		//======== pnlButtons ========
		{
			pnlButtons.setLayout(new FlowLayout(FlowLayout.RIGHT, 5, 0));

			//---- btnOkay ----
			btnOkay.setText(LocaleBundle.getString("MoveTargetDialog.btnOkay.text"));
			btnOkay.addActionListener(e -> onOkay());
			pnlButtons.add(btnOkay);

			//---- btnCancel ----
			btnCancel.setText(LocaleBundle.getString("UIGeneric.btnCancel.text"));
			btnCancel.addActionListener(e -> onCancel());
			pnlButtons.add(btnCancel);
		}
		contentPane.add(pnlButtons, CC.xywh(2, 10, 3, 1, CC.FILL, CC.DEFAULT));
		setSize(600, 500);
		setLocationRelativeTo(getOwner());
		// JFormDesigner - End of component initialization  //GEN-END:initComponents
	}

	// JFormDesigner - Variables declaration - DO NOT MODIFY  //GEN-BEGIN:variables
	private JLabel lblInfo;
	private JLabel lblHint;
	private JLabel lblFilter;
	private JTextField edFilter;
	private JPanel pnlLists;
	private JScrollPane scrlSeries;
	private JList<CCSeries> lsSeries;
	private JScrollPane scrlSeasons;
	private JList<CCSeason> lsSeasons;
	private JPanel pnlButtons;
	private JButton btnOkay;
	private JButton btnCancel;
	// JFormDesigner - End of variables declaration  //GEN-END:variables
}
