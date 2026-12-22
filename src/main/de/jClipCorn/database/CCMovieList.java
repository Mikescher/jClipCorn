package de.jClipCorn.database;

import de.jClipCorn.Globals;
import de.jClipCorn.Main;
import de.jClipCorn.database.covertab.CCMemoryCoverCache;
import de.jClipCorn.database.covertab.ICoverCache;
import de.jClipCorn.database.databaseElement.*;
import de.jClipCorn.database.databaseElement.caches.ICalculationCache;
import de.jClipCorn.database.databaseElement.caches.MovieListCache;
import de.jClipCorn.database.databaseElement.columnTypes.*;
import de.jClipCorn.database.driver.CCDatabase;
import de.jClipCorn.database.driver.DatabaseConnectResult;
import de.jClipCorn.database.driver.DatabaseStructure;
import de.jClipCorn.database.driver.PublicDatabaseInterface;
import de.jClipCorn.database.elementProps.IEProperty;
import de.jClipCorn.database.elementProps.impl.EProperty;
import de.jClipCorn.database.history.CCDatabaseHistory;
import de.jClipCorn.database.util.CCDBUpdateListener;
import de.jClipCorn.database.util.iterators.*;
import de.jClipCorn.features.log.CCLog;
import de.jClipCorn.features.statistics.snapshots.CCStatSnapshot;
import de.jClipCorn.features.statistics.snapshots.StatSnapshotWriter;
import de.jClipCorn.features.nfo.NFOAutoUpdateListener;
import de.jClipCorn.features.serialization.xmlexport.DatabaseXMLExporter;
import de.jClipCorn.features.serialization.xmlexport.ExportOptions;
import de.jClipCorn.features.transactionLog.CCTransactionLog;
import de.jClipCorn.gui.frames.initialConfigFrame.InitialConfigFrame;
import de.jClipCorn.gui.localization.LocaleBundle;
import de.jClipCorn.util.listener.ProgressCallbackMessageStepListener;
import de.jClipCorn.gui.mainFrame.MainFrame;
import de.jClipCorn.properties.CCProperties;
import de.jClipCorn.properties.ICCPropertySource;
import de.jClipCorn.properties.enumerations.CCDatabaseDriver;
import de.jClipCorn.util.DriveMap;
import de.jClipCorn.util.adapter.CCDBUpdateAdapter;
import de.jClipCorn.util.comparator.CCAnimeSeasonComparator;
import de.jClipCorn.util.comparator.CCDatabaseElementComparator;
import de.jClipCorn.util.comparator.CCMovieComparator;
import de.jClipCorn.util.comparator.CCSeriesComparator;
import de.jClipCorn.util.datatypes.*;
import de.jClipCorn.util.datetime.CCDate;
import de.jClipCorn.util.exceptions.CCFormatException;
import de.jClipCorn.util.filesystem.CCPath;
import de.jClipCorn.util.filesystem.FSPath;
import de.jClipCorn.util.filesystem.FilesystemUtils;
import de.jClipCorn.util.helper.ApplicationHelper;
import de.jClipCorn.util.helper.ChecksumHelper;
import de.jClipCorn.util.helper.DialogHelper;
import de.jClipCorn.util.helper.SwingUtils;
import de.jClipCorn.util.http.WebConnectionLayer;
import de.jClipCorn.util.lambda.Func0to0;
import de.jClipCorn.util.lambda.Func1to0WithGenericException;
import de.jClipCorn.util.lambda.Func4to0;
import de.jClipCorn.util.sqlwrapper.CCSQLKVKey;
import de.jClipCorn.util.sqlwrapper.SQLWrapperException;
import de.jClipCorn.util.stream.CCStream;
import de.jClipCorn.util.stream.CCStreams;
import de.jClipCorn.util.stream.IterableStream;
import org.jdom2.Document;
import org.jdom2.Element;

import java.awt.*;
import java.lang.reflect.InvocationTargetException;
import java.sql.SQLException;
import java.util.*;
import java.util.List;

public class CCMovieList implements ICCPropertySource {
	private final List<CCDatabaseElement> list = new Vector<>();
	
	private final List<CCDBUpdateListener> listener = new Vector<>();
	private final List<Func4to0<IEProperty, CCMovie, Object, Object>> propMovieChangedListener = new ArrayList<>();
	private final List<Func4to0<IEProperty, CCSeries, Object, Object>> propSeriesChangedListener = new ArrayList<>();
	private final List<Func4to0<IEProperty, CCSeason, Object, Object>> propSeasonChangedListener = new ArrayList<>();
	private final List<Func4to0<IEProperty, CCEpisode, Object, Object>> propEpisodeChangedListener = new ArrayList<>();

	
	private CCDatabase  database;
	private StatSnapshotWriter statSnapshots = null;
	private ICoverCache coverCache;

	private final List<CCGroup> databaseGroups;

	private CCTransactionLog transactionLog = null;

	private final CCProperties ccproperties;

	private final WebConnectionLayer _webConn;
	private final MovieListCache _cache;

	private boolean blocked   = false;
	private boolean isLoading = false;
	private boolean isLoaded  = false;

	private CCMovieList(CCDatabase db, CCProperties ccprops) {
		this.ccproperties = ccprops;

		this.databaseGroups = new ArrayList<>();
		this.database = db;

		this.coverCache = db.createCoverCache(ccprops);

		this.coverCache.init();

		_webConn = WebConnectionLayer.create(ccprops);
		_cache = new MovieListCache(this);

		addChangeListener(new CCDBUpdateAdapter(){ @Override public void onChangeDatabaseElement(CCDatabaseElement root, ICCDatabaseStructureElement el, String[] p) { CCLog.addMovieListChangeEvent(root, el, p); } });
		addChangeListener(new NFOAutoUpdateListener(this));

		addMoviePropChangeListener(ChecksumHelper::clearMoviePropsIfNeccessary);
		addEpisodePropChangeListener(ChecksumHelper::clearEpisodePropsIfNeccessary);

		if (!Main.ARG_READONLY && !database.isInMemory() && ccprops.PROP_DATABASE_TRANSACTION_LOG.getValue()) {
			transactionLog = new CCTransactionLog(this);
			transactionLog.register(this);
		}

		// snapshotting an in-memory test database would make the chart tests depend on the current date
		if (!Main.ARG_READONLY && !database.isInMemory()) {
			statSnapshots = new StatSnapshotWriter(this, database);
		}
	}

	public static CCMovieList createInstanceMovieList(CCProperties ccprops, CCDatabase db) {
		return new CCMovieList(db, ccprops);
	}

	public static CCMovieList recreateRawForUnitTests(CCDatabase db, CCProperties ccprops, ICoverCache coverCache) {
		var ml = new CCMovieList(db, ccprops);
		ml.coverCache = coverCache;

		ml.fillForTests();
		
		return ml;
	}
	
	public static CCMovieList createNewInMemoryForTests() {
		var db = CCDatabase.createInMemory();

		var r = db.tryconnect();
		if (r != DatabaseConnectResult.SUCESS_CONNECTED && r != DatabaseConnectResult.SUCCESS_CREATED) throw new Error(String.valueOf(r));

		var ccprops = CCProperties.createAndLoad(db);
		
		var ml = new CCMovieList(db, ccprops);

		ml.fillForTests();

		return ml;
	}
	
	public static CCMovieList createStub() {
		var ccprops = CCProperties.createInMemory();
		return new CCMovieList(CCDatabase.createStub(), ccprops);
	}

	public static CCMovieList connectAndLoadDirect(CCDatabaseDriver drv, FSPath directory, String dbName, boolean readonly, boolean allowCreate) throws Exception {
		var db = CCDatabase.create(drv, directory, dbName, readonly);

		var r = db.tryconnect();
		if (r != DatabaseConnectResult.SUCESS_CONNECTED && r != DatabaseConnectResult.SUCCESS_CREATED) throw new Exception(String.valueOf(r));
		if (!allowCreate && r == DatabaseConnectResult.SUCCESS_CREATED) throw new Exception(String.valueOf(r));

		var ccprops = CCProperties.createAndLoad(db);

		var ml = new CCMovieList(db, ccprops);

		db.fillGroups(ml);
		db.fillMovieList(ml);
		db.fillCoverCache(ml.coverCache, true);
		
		return ml;
	}

	public void connectAndLoad(final MainFrame mf, Func0to0 postInit) {
		new Thread(() ->
		{
			Globals.TIMINGS.start(Globals.TIMING_LOAD_TOTAL);
			{
				isLoading = true;
				isLoaded  = false;

				mf.beginBlockingIntermediate();

				// an exception must not leave the frame blocked, the user could not even reach the settings to fix its cause
				try {
					testDatabaseVersion();

					Globals.TIMINGS.start(Globals.TIMING_LOAD_DATABASE);
					{
						Globals.TIMINGS.start(Globals.TIMING_LOAD_FILTERS);
						{
							mf.loadFilters();
						}
						Globals.TIMINGS.stop(Globals.TIMING_LOAD_FILTERS);

						Globals.TIMINGS.start(Globals.TIMING_LOAD_MOVIELIST_FILL_GROUPS);
						{
							database.fillGroups(CCMovieList.this);
						}
						Globals.TIMINGS.stop(Globals.TIMING_LOAD_MOVIELIST_FILL_GROUPS);

						Globals.TIMINGS.start(Globals.TIMING_LOAD_MOVIELIST_FILL_ELEMENTS);
						{
							database.fillMovieList(CCMovieList.this);
						}
						Globals.TIMINGS.stop(Globals.TIMING_LOAD_MOVIELIST_FILL_ELEMENTS);

						Globals.TIMINGS.start(Globals.TIMING_LOAD_MOVIELIST_FILL_COVERS);
						{
							database.fillCoverCache(coverCache, ccprops().PROP_DATABASE_LOAD_ALL_COVERDATA.getValue());
						}
						Globals.TIMINGS.stop(Globals.TIMING_LOAD_MOVIELIST_FILL_COVERS);
					}
					Globals.TIMINGS.stop(Globals.TIMING_LOAD_DATABASE);

					fireOnAfterLoad();
				} catch (Throwable e) {
					// a partially loaded list would hide the error and invite edits on incomplete data
					discardLoadedData();

					// not addFatalError(), that would terminate the application
					CCLog.addError(LocaleBundle.getString("LogMessage.ErrorLoadDB"), e); //$NON-NLS-1$
					DialogHelper.showDispatchError(mf, LocaleBundle.getString("Dialogs.GenericCaption.Error"), LocaleBundle.getString("LogMessage.ErrorLoadDB")); //$NON-NLS-1$ //$NON-NLS-2$
				}

				if (postInit != null) SwingUtils.invokeLater(postInit::invoke);

				isLoading = false;
				isLoaded  = true;
			}
			Globals.TIMINGS.stop(Globals.TIMING_LOAD_TOTAL);

			Globals.TIMINGS.stop(Globals.TIMING_STARTUP_TOTAL);

			mf.endBlockingIntermediate();

			// Schedule delayed background sync of history from main DB to history DB
			new Thread(() ->
			{
				try { Thread.sleep(15_000); } catch (InterruptedException e) { return; } //$NON-NLS-1$
				try { database.syncHistoryToHistoryDb(); } catch (Exception e) { CCLog.addError(e); } //$NON-NLS-1$
			}, "THREAD_HISTORY_SYNC").start(); //$NON-NLS-1$

			// Record today's statistics snapshot - after the history sync, so the two never contend for
			// the row-write lock
			if (statSnapshots != null) {
				new Thread(() ->
				{
					try { Thread.sleep(30_000); } catch (InterruptedException e) { return; }
					try { statSnapshots.updateToday(); } catch (Exception e) { CCLog.addError(e); }
				}, "THREAD_STAT_SNAPSHOT").start(); //$NON-NLS-1$
			}

		}, "THREAD_LOAD_DATABASE").start(); //$NON-NLS-1$
	}

	public void forceReconnectAndReloadForTests() {
		// do no call clear, we only want to remove RAM values

		databaseGroups.clear();
		list.clear();

		((CCMemoryCoverCache)coverCache).resetForTestReload();

		fillForTests();
	}

	private void fillForTests() {
		try {
			database.fillGroups(this);
			database.fillMovieList(this);
		} catch (SQLException | CCFormatException | SQLWrapperException e) {
			throw new Error(e);
		}
		database.fillCoverCache(coverCache, true);
	}

	/** Memory only - the database rows stay untouched. */
	private void discardLoadedData() {
		try {
			SwingUtils.invokeAndWaitConditionalThrow(() ->
			{
				list.clear();
				databaseGroups.clear();
				_cache.bust();
			});
		} catch (InvocationTargetException | InterruptedException e) {
			CCLog.addError(e);
		}
		fireOnRefresh();
	}

	public CCProperties ccprops() {
		return ccproperties;
	}

	public void showInitialWizard() {
		if (database.isFirstLaunch()) {
			boolean cont = InitialConfigFrame.ShowWizard(this);
			
			if (!cont) {
				ApplicationHelper.exitApplication(0, true);
			}
		}
	}

	public boolean isInitializingOrIsLoading() {
		return isLoading || !isLoaded;
	}

	public boolean isLoaded() {
		return isLoaded;
	}

	// Test-only: put the (in-memory) movielist into the "fully loaded" state that the real app reaches
	// after connectAndLoadDirect(), so that loading-gated listeners (e.g. the ChecksumHelper clear-listener)
	// become active - the in-memory test factories do not go through the load path.
	public void markLoadedForUnitTests() {
		isLoaded = true;
	}

	public CCDatabaseElement getDatabaseElementBySort(int row) { // WARNIG SORT <> MOVIEID || SORT IN DATABASE (SORTED BY MOVIEID)
		return list.get(row);
	}
	
	public int getSortByDatabaseElement(CCDatabaseElement el) {
		return list.indexOf(el);
	}

	public int getElementCount() {
		return list.size();
	}

	public int getTotalDatabaseCount() {
		return _cache.getInt(MovieListCache.TOTAL_DATABASE_COUNT, null, ml->
		{
			int c = 0;
			for (CCDatabaseElement dbe : list) {
				if (dbe.isMovie()) {
					c++;
				} else {
					c += dbe.asSeries().getEpisodeCount();
				}
			}
			return c;
		});
	}

	public int getTotalDatabaseElementCount() {
		return _cache.getInt(MovieListCache.TOTAL_DATABASE_ELEMENT_COUNT, null, ml->
		{
			int c = 0;
			for (CCDatabaseElement dbe : list) {
				if (dbe.isMovie()) {
					c++;
				} else {
					c++;
					c += dbe.asSeries().getSeasonCount();
					c += dbe.asSeries().getEpisodeCount();
				}
			}
			return c;
		});
	}

	public int getViewedCount() {
		return _cache.get(MovieListCache.VIEWED_COUNT, Tuple1.Create(ccprops().PROP_INCLUDE_SERIES_IN_VIEWEDCOUNT.getValue()), ml->
		{
			int v = 0;
			for (CCDatabaseElement m : list) {
				if (m.isMovie()) {
					if (m.asMovie().isViewed()) {
						v++;
					}
				} else if (ccprops().PROP_INCLUDE_SERIES_IN_VIEWEDCOUNT.getValue()) {
					if (m.asSeries().isViewed()) {
						v++;
					}
				}
			}
			return v;
		});
	}

	public CCDatabaseElement findDatabaseElement(CCUUID id) {
		for (CCDatabaseElement m : list) {
			if (m.getID().equals(id)) {
				return m;
			}
		}
		return null;
	}

	public CCMovie findDatabaseMovie(CCUUID id) {
		CCDatabaseElement e = findDatabaseElement(id);
		
		if (e.isMovie()) return e.asMovie();
		
		return null;
	}

	public CCSeries findDatabaseSeries(CCUUID id) {
		CCDatabaseElement e = findDatabaseElement(id);
		
		if (e instanceof CCSeries) return e.asSeries();
		
		return null;
	}

	public CCMovie createNewMovie(Func1to0WithGenericException<CCMovie, Exception> initFunc) throws Exception {
		CCMovie mov = database.createNewEmptyMovie(this);
		list.add(mov);
		_cache.bust();

		try
		{
			mov.beginUpdating();
			initFunc.invoke(mov);
			fireOnAddDatabaseElement(mov);
		} finally {
			mov.endUpdating();
		}


		return mov;
	}

	public CCSeries createNewSeries(Func1to0WithGenericException<CCSeries, Exception> initFunc) throws Exception {
		CCSeries s = database.createNewEmptySeries(this);
		list.add(s);
		_cache.bust();

		try
		{
			s.beginUpdating();
			initFunc.invoke(s);
			fireOnAddDatabaseElement(s);
		} finally {
			s.endUpdating();
		}


		return s;
	}

	public CCSeason createNewSeason(CCSeries ser, Func1to0WithGenericException<CCSeason, Exception> initFunc) throws Exception {
		CCSeason seas = database.createNewEmptySeason(ser);
		ser.directlyInsertSeason(seas);

		try {
			seas.beginUpdating();
			initFunc.invoke(seas);
			fireOnChangeDatabaseElement(ser, ser, new String[]{"@SEASONS"});  //$NON-NLS-1$
			fireOnAddSeason(seas);
		} finally {
			seas.endUpdating();
		}

		return seas;
	}

	public CCEpisode createNewEpisode(CCSeason sea, Func1to0WithGenericException<CCEpisode, Exception> initFunc) throws Exception {
		CCEpisode epi = database.createNewEmptyEpisode(sea);
		sea.directlyInsertEpisode(epi);

		try
		{
			epi.beginUpdating();
			initFunc.invoke(epi);
			fireOnChangeDatabaseElement(sea.getSeries(), sea, new String[]{"@EPISODES"});  //$NON-NLS-1$
			fireOnAddEpisode(epi);
		} finally {
			epi.endUpdating();
		}

		return epi;
	}

	// Only used by CCDatabase.fillMovieList
	public void directlyInsert(final CCDatabaseElement m) {
		try {
			SwingUtils.invokeAndWaitConditionalThrow(() -> {
				list.add(m);
				_cache.bust();
				fireOnAddDatabaseElement(m);
			});
		} catch (InvocationTargetException | InterruptedException e) {
			CCLog.addError(e);
		}
	}

	// Only used by CCDatabase.fillMovieList
	public void directlyInsert(final List<CCDatabaseElement> m) {
		try {
			SwingUtils.invokeAndWaitConditionalThrow(() ->
			{
				list.addAll(m);
				_cache.bust();
			});
		} catch (InvocationTargetException | InterruptedException e) {
			CCLog.addError(e);
		}
	}

	public void clear() { // Serious method is doing serious business
		while (!list.isEmpty()) {
			remove(list.get(0));
		}
		_cache.bust();
	}

	public void addChangeListener(CCDBUpdateListener l) {
		listener.add(l);
	}

	public void removeChangeListener(CCDBUpdateListener l) {
		listener.remove(l);
	}

	private void fireOnAddDatabaseElement(final CCDatabaseElement el) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnAddDatabaseElement(el));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onAddDatabaseElement(el);
	}

	private void fireOnAddSeason(final CCSeason el) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnAddSeason(el));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onAddSeason(el);
	}

	private void fireOnAddEpisode(final CCEpisode el) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnAddEpisode(el));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onAddEpisode(el);
	}

	private void fireOnChangeDatabaseElement(final CCDatabaseElement el, final ICCDatabaseStructureElement actual, final String[] dirtyProps) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnChangeDatabaseElement(el, actual, dirtyProps));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onChangeDatabaseElement(el, actual, dirtyProps);
	}

	private void fireOnRemDatabaseElement(final CCDatabaseElement el) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnRemDatabaseElement(el));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onRemDatabaseElement(el);
	}

	private void fireOnRemSeason(final CCSeason el) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnRemSeason(el));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onRemSeason(el);
	}

	private void fireOnRemEpisode(final CCEpisode el) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> fireOnRemEpisode(el));
			return;
		}

		for (CCDBUpdateListener l : listener) l.onRemEpisode(el);
	}

	private void fireOnAfterLoad() {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(this::fireOnAfterLoad);
			return;
		}
		
		database.upgrader.onAfterConnect(this, database);
		database.userDataUpgrader.onAfterConnect(this, database);

		for (CCDBUpdateListener l : listener) {
			l.onAfterLoad();
		}
	}

	public void fireOnRefresh() {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(this::fireOnRefresh);
			return;
		}

		for (CCDBUpdateListener l : listener) {
			l.onRefresh();
		}
	}

	public boolean update(CCMovie el) {
		var dirtyProps = el.getDirty();

		if (database.isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$

			try {
				el.beginUpdating();
				database.updateMovieFromDatabase(el);
			} finally {
				el.abortUpdating();
			}
			
			return true;
		}

		var ok = database.updateMovieInDatabase(el);

		fireOnChangeDatabaseElement(el, el, dirtyProps);

		return ok;
	}

	public boolean update(CCEpisode ep) {
		var dirtyProps = ep.getDirty();

		if (database.isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$

			try {
				ep.beginUpdating();
				database.updateEpisodeFromDatabase(ep);
			} finally {
				ep.abortUpdating();
			}
			
			return true;
		}

		var ok = database.updateEpisodeInDatabase(ep);

		fireOnChangeDatabaseElement(ep.getSeries(), ep, dirtyProps);

		return ok;
	}

	public boolean update(CCSeries se) {
		var dirtyProps = se.getDirty();

		if (database.isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$

			try {
				se.beginUpdating();
				database.updateSeriesFromDatabase(se);
			} finally {
				se.abortUpdating();
			}
			
			return true;
		}
		
		var ok = database.updateSeriesInDatabase(se);

		fireOnChangeDatabaseElement(se, se, dirtyProps);

		return ok;
	}

	public boolean update(CCSeason sa) {
		var dirtyProps = sa.getDirty();

		if (database.isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$

			try {
				sa.beginUpdating();
				database.updateSeasonFromDatabase(sa);
			} finally {
				sa.abortUpdating();
			}
			
			return true;
		}

		var ok = database.updateSeasonInDatabase(sa);

		fireOnChangeDatabaseElement(sa.getSeries(), sa, dirtyProps);

		return ok;
	}

	public ICoverCache getCoverCache() {
		return coverCache;
	}

	public int getCoverCount() {
		return coverCache.getCoverCount();
	}
	
	public void removeEpisodeFromDatabase(CCEpisode ep) {
		database.removeFromEpisodes(ep.getID());

		fireOnChangeDatabaseElement(ep.getSeries(), ep.getSeason(), new String[]{"@EPISODES"});  //$NON-NLS-1$
		fireOnRemEpisode(ep);
	}
	
	public void removeSeasonDatabase(CCSeason s) {
		database.removeFromSeasons(s.getID());

		fireOnChangeDatabaseElement(s.getSeries(), s.getSeries(), new String[]{"@SEASONS"});  //$NON-NLS-1$
		fireOnRemSeason(s);
	}

	/**
	 * Moves a season (with all its episodes) into another series.
	 * Only the database is changed, the video files stay where they are.
	 */
	public boolean moveSeason(CCSeason season, CCSeries target) {
		if (isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$
			return false;
		}

		CCSeries source = season.getSeries();
		if (source == target) return true;

		relocateSeason(season, target);

		if (!database.updateSeasonInDatabase(season)) {
			relocateSeason(season, source);
			return false;
		}

		if (transactionLog != null) transactionLog.logSeasonMoved(season, source, target);

		// source before target: both can resolve to the same NFO file, which must end up with the content of the target
		fireOnChangeDatabaseElement(source, source, new String[]{"@SEASONS"}); //$NON-NLS-1$
		fireOnChangeDatabaseElement(target, target, new String[]{"@SEASONS"}); //$NON-NLS-1$
		fireOnChangeDatabaseElement(target, season, new String[]{"@SERIES"});  //$NON-NLS-1$

		return true;
	}

	private void relocateSeason(CCSeason season, CCSeries target) {
		season.getSeries().directlyRemoveSeason(season);
		season.directlySetSeries(target);
		target.directlyInsertSeason(season);
		target.enforceOrder();

		season.getCache().bust();
		for (CCEpisode ep : season.getEpisodeList()) ep.getCache().bust();
	}

	/**
	 * Moves episodes into another season (of the same or of a different series).
	 * Only the database is changed, the video files stay where they are.
	 */
	public boolean moveEpisodes(List<CCEpisode> episodes, CCSeason target) {
		if (isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$
			return false;
		}

		boolean ok = true;

		Set<CCSeason>   sources = new LinkedHashSet<>();
		List<CCEpisode> moved   = new ArrayList<>();

		for (CCEpisode ep : new ArrayList<>(episodes)) {
			CCSeason source = ep.getSeason();
			if (source == target) continue;

			relocateEpisode(ep, target);

			if (!database.updateEpisodeInDatabase(ep)) {
				relocateEpisode(ep, source);
				ok = false;
				break;
			}

			if (transactionLog != null) transactionLog.logEpisodeMoved(ep, source, target);

			sources.add(source);
			moved.add(ep);
		}

		if (moved.isEmpty()) return ok;

		// source before target: both can resolve to the same NFO file, which must end up with the content of the target
		for (CCSeason source : sources) fireOnChangeDatabaseElement(source.getSeries(), source, new String[]{"@EPISODES"}); //$NON-NLS-1$
		fireOnChangeDatabaseElement(target.getSeries(), target, new String[]{"@EPISODES"}); //$NON-NLS-1$
		for (CCEpisode ep : moved) fireOnChangeDatabaseElement(target.getSeries(), ep, new String[]{"@SEASON"}); //$NON-NLS-1$

		return ok;
	}

	private void relocateEpisode(CCEpisode ep, CCSeason target) {
		ep.getSeason().directlyRemoveEpisode(ep);
		ep.directlySetSeason(target);
		target.directlyInsertEpisode(ep);
		target.enforceOrder();

		ep.getCache().bust();
	}

	public int getTotalLength(boolean includeMovies, boolean includeSeries) {
		return _cache.getInt(MovieListCache.TOTAL_LENGTH, Tuple.Create(includeMovies, includeSeries), ml->
		{
			int v = 0;
			for (CCDatabaseElement m : list) {
				if (includeMovies && m.isMovie())  v += m.asMovie().Length.get();
				if (includeSeries && m.isSeries()) v += m.asSeries().getLength();
			}
			return v;
		});
	}

	public CCFileSize getTotalSize(boolean includeMovies, boolean includeSeries) {
		return _cache.get(MovieListCache.TOTAL_SIZE, Tuple.Create(includeMovies, includeSeries), ml->
		{
			long bytes = 0;
			for (CCDatabaseElement m : list) {
				if (includeMovies && m.isMovie())  bytes += m.asMovie().FileSize.get().getBytes();
				if (includeSeries && m.isSeries()) bytes += m.asSeries().getFilesize().getBytes();
			}
			return new CCFileSize(bytes);
		});
	}

	public boolean contains(CCDatabaseElement m) {
		return list.contains(m);
	}

	public void remove(final CCDatabaseElement el) {
		if (!EventQueue.isDispatchThread()) {
			try {
				SwingUtils.invokeAndWaitConditionalThrow(() -> remove(el));
			} catch (InvocationTargetException | InterruptedException e) {
				CCLog.addError(e);
			}
			return;
		}

		if (this.contains(el)) {
			if (el.isMovie()) {
				removeMovie(el.asMovie());
			} else {
				removeSeries(el.asSeries());
			}

			_cache.bust();

			fireOnRemDatabaseElement(el);
		}
	}

	private void removeMovie(CCMovie m) {
		list.remove(m);
		database.removeFromMovies(m.getID());

		m.getCoverID().ifPresent(getCoverCache()::deleteCover);

		_cache.bust();
	}

	private void removeSeries(CCSeries s) {
		list.remove(s);
		for (int i = s.getSeasonCount() - 1; i >= 0; i--) {
			s.deleteSeason(s.getSeasonByArrayIndex(i));
		}
		database.removeFromSeries(s.getID());
		
		s.getCoverID().ifPresent(getCoverCache()::deleteCover);

		_cache.bust();
	}

	public List<CCDatabaseElement> getRawList() {
		return list;
	}

	public int getMovieCount() {
		return _cache.getInt(MovieListCache.MOVIE_COUNT, null, ml -> iteratorMovies().count());
	}
	
	public int getSeriesCount() {
		return _cache.getInt(MovieListCache.SERIES_COUNT, null, ml -> iteratorSeries().count());
	}

	public int getEpisodeCount() {
		return _cache.getInt(MovieListCache.EPISODE_COUNT, null, ml -> iteratorEpisodes().count());
	}

	public int getSeasonCount() {
		return _cache.getInt(MovieListCache.SEASON_COUNT, null, ml -> iteratorSeasons().count());
	}

	public List<String> getZyklusList() {
		return _cache.get(MovieListCache.ZYKLUS_LIST, null, ml->
		{
			List<String> result = new ArrayList<>();

			for (CCMovie mov : iteratorMovies()) {
				String zyklus = mov.Zyklus.get().getTitle();
				if (!result.contains(zyklus) && !zyklus.isEmpty()) {
					result.add(zyklus);
				}
			}

			Collections.sort(result);

			return result;
		});
	}

	public List<Integer> getYearList() {
		return _cache.get(MovieListCache.YEAR_LIST, null, ml->
		{
			List<Integer> result = new ArrayList<>();

			for (CCMovie mov : iteratorMovies()) {
				var oyear = mov.Year.get();
				if (oyear.isEmpty()) continue;
				Integer year = oyear.get();
				if (!result.contains(year)) {
					result.add(year);
				}
			}

			Collections.sort(result);

			return result;
		});
	}

	public List<CCGenre> getGenreList() {
		return _cache.get(MovieListCache.GENRE_LIST, null, ml->
		{
			List<CCGenre> result = new ArrayList<>();

			for (CCDatabaseElement el : list) {
				for (int j = 0; j < el.Genres.get().getGenreCount(); j++) {
					if (!result.contains(el.Genres.get().getGenre(j))) {
						result.add(el.Genres.get().getGenre(j));
					}
				}
			}

			Collections.sort(result);

			return result;
		});
	}

	public List<String> getSpecialVersionList() {
		return _cache.get(MovieListCache.SPECIAL_VERSION_LIST, null, ml->
		{
			List<String> result = new ArrayList<>();

			for (CCDatabaseElement el : list) {
				for (String specialVersion : el.SpecialVersion.get()) {
					if (!result.contains(specialVersion) && !specialVersion.isEmpty()) {
						result.add(specialVersion);
					}
				}
			}

			Collections.sort(result);

			return result;
		});
	}

	public List<String> getAnimeSeasonList() {
		return _cache.get(MovieListCache.ANIME_SEASON_LIST, null, ml->
		{
			List<String> result = new ArrayList<>();

			for (CCDatabaseElement el : list) {
				for (String season : el.getAnimeSeason()) {
					if (!result.contains(season) && !season.isEmpty()) {
						result.add(season);
					}
				}
			}

			Collections.sort(result, new CCAnimeSeasonComparator());

			return result;
		});
	}

	public List<String> getAnimeStudioList() {
		return _cache.get(MovieListCache.ANIME_STUDIO_LIST, null, ml->
		{
			List<String> result = new ArrayList<>();

			for (CCDatabaseElement el : list) {
				for (String studio : el.getAnimeStudio()) {
					if (!result.contains(studio) && !studio.isEmpty()) {
						result.add(studio);
					}
				}
			}

			Collections.sort(result);

			return result;
		});
	}

	public void shutdown() {
		shutdown(msg -> {});
	}

	public void shutdown(ProgressCallbackMessageStepListener onStep) {
		// has to flush before the connection goes away
		if (statSnapshots != null) {
			onStep.step(LocaleBundle.getString("ShutdownFrame.step.StatSnapshots")); //$NON-NLS-1$
			statSnapshots.shutdown();
		}

		if (database != null) { // Close even after Intialize AV's
			database.disconnect(ccprops().PROP_DATABASE_CLEANSHUTDOWN.getValue(), onStep);
		}
	}

	public FSPath getDatabaseDirectory() {
		return database.getDBPath();
	}

	public String getDatabaseName() {
		return database.getDBName();
	}
	
	public List<FSPath> getAbsolutePathList(boolean includeSeries) {
		List<FSPath> result = new ArrayList<>();
		
		for (CCDatabaseElement el : list) {
			if (el.isMovie()) {
				for (var p: el.asMovie().getParts()) result.add(p.toFSPath(this));
			} else if (includeSeries){
				for (var e: el.asSeries().getEpisodeList()) if (!e.Part.get().isEmpty()) result.add(e.Part.get().toFSPath(this));
			}
		}
		
		return result;
	}

	public void resetAllMovieViewed() {
		for (CCMovie mov : iteratorMovies()) mov.ViewedHistory.set(CCDateTimeList.createEmpty());
	}
	
	public CCMovie findfirst(CCMovieZyklus zyklus) {
		for (CCMovie mov : iteratorMovies()) {
			if (mov.Zyklus.get().equals(zyklus)) {
				return mov;
			}
		}
		
		return null;
	}

	public FSPath getCommonPathForMovieFileChooser() {
		var p = getMoviesRootDir(false);
		if (p.isEmpty()) p = getSeriesRootDir(false);
		if (p.isEmpty()) p = FilesystemUtils.getRealSelfDirectory();
		if (p.isEmpty()) p = FilesystemUtils.getAbsoluteSelfDirectory(ccprops());
		return p;
	}

	public FSPath getCommonPathForSeriesFileChooser() {
		var p = getSeriesRootDir(false);
		if (p.isEmpty()) p = getMoviesRootDir(false);
		if (p.isEmpty()) p = FilesystemUtils.getRealSelfDirectory();
		if (p.isEmpty()) p = FilesystemUtils.getAbsoluteSelfDirectory(ccprops());
		return p;
	}

	// An unset anime root falls back to the regular root
	public CCPath getSeriesRoot(boolean anime) {
		if (anime) {
			var p = ccprops().PROP_PATHSYNTAX_ANIMESERIESROOT.getValue();
			if (!p.isEmpty()) return p;
		}
		return ccprops().PROP_PATHSYNTAX_SERIESROOT.getValue();
	}

	public FSPath getSeriesRootDir(boolean anime) {
		return getSeriesRoot(anime).toFSPath(this);
	}

	// An unset anime root falls back to the regular root
	public CCPath getMoviesRoot(boolean anime) {
		if (anime) {
			var p = ccprops().PROP_PATHSYNTAX_ANIMEMOVIEROOT.getValue();
			if (!p.isEmpty()) return p;
		}
		return ccprops().PROP_PATHSYNTAX_MOVIEROOT.getValue();
	}

	public FSPath getMoviesRootDir(boolean anime) {
		return getMoviesRoot(anime).toFSPath(this);
	}

	public List<FSPath> getAllRootDirs() {
		var r = new ArrayList<FSPath>();
		for (var p : List.of(getMoviesRootDir(false), getMoviesRootDir(true), getSeriesRootDir(false), getSeriesRootDir(true))) {
			if (p.isEmpty() || r.contains(p)) continue;
			r.add(p);
		}
		return r;
	}

	public Map<String, List<CCMovie>> listAllZyklus() {
		Map<String, List<CCMovie>> map = new TreeMap<>(); // TreeMap is ordered by default
		
		for (CCMovie curr : iteratorMovies()) {
			if (! curr.hasZyklus()) continue;
			
			String zyklus = curr.Zyklus.get().getTitle();
			if (! map.containsKey(curr.Zyklus.get().getTitle())) {
				map.put(zyklus, new ArrayList<>());
			}
			map.get(zyklus).add(curr);
		}

		return map;
	}
	
	public CCStream<CCDatabaseElement> iteratorElements() {
		return new IterableStream<>(list);
	}
	
	public CCStream<CCDatabaseElement> iteratorElementsSorted() {
		return new IterableStream<>(list).sort(new CCDatabaseElementComparator());
	}
	
	public CCStream<CCMovie> iteratorMovies() {
		return new MoviesIterator(list);
	}
	
	public CCStream<CCMovie> iteratorMoviesSorted() {
		return iteratorMovies().sort(new CCMovieComparator());
	}
	
	public CCStream<CCSeries> iteratorSeries() {
		return new SeriesIterator(list);
	}

	public CCStream<CCSeries> iteratorSeriesSorted() {
		return iteratorSeries().sort(new CCSeriesComparator());
	}
	
	public CCStream<CCEpisode> iteratorEpisodes() {
		return new EpisodesIterator(list);
	}
	
	public CCStream<ICCPlayableElement> iteratorPlayables() {
		return new PlayablesIterator(list);
	}
	
	public CCStream<CCSeason> iteratorSeasons() {
		return new SeasonsIterator(list);
	}
	
	public CCStream<ICCDatedElement> iteratorDatedElements() {
		return new DatedElementsIterator(list);
	}

	public CCStream<ICCDatabaseStructureElement> iteratorStructureElements() {
		return new StructureElementsIterator(list);
	}

	public Document getElementsAsXML() {
		return DatabaseXMLExporter.export(list, new ExportOptions(false, false, false, true));
	}
	
	@SuppressWarnings("nls")
	public Document getGroupsAsXML() {
		Document xml = new Document(new Element("database"));
		Element root = xml.getRootElement();
		root.setAttribute("version", Main.VERSION);
		root.setAttribute("dbversion", Main.DBVERSION);
		root.setAttribute("date", CCDate.getCurrentDate().toStringSerialize());
		
		Element relg = new Element("groups");
		root.addContent(relg);
		
		relg.setAttribute("count", Integer.toString(databaseGroups.size()));
		
		for (CCGroup el : databaseGroups) {
			Element g = new Element("group");
			g.setAttribute("name", el.Name);
			g.setAttribute("ordering", Integer.toString(el.Order));
			g.setAttribute("color", el.HexColor.getHex());
			g.setAttribute("serialize", el.DoSerialize ? "true" : "false");
			g.setAttribute("parent", el.Parent);
			relg.addContent(g);
		}
		
		return xml;
	}
	
	@SuppressWarnings("nls")
	public Document getDBInfoAsXML() {
		Document xml = new Document(new Element("database"));
		Element root = xml.getRootElement();
		root.setAttribute("version", Main.VERSION);
		root.setAttribute("dbversion", Main.DBVERSION);
		root.setAttribute("date", CCDate.getCurrentDate().toStringSerialize());
		
		Element rdbi = new Element("info");
		root.addContent(rdbi);
		
		for (CCSQLKVKey key : DatabaseStructure.INFOKEYS) {
			String v = database.readInformationFromDB(key, null);
			if (v != null) {
				Element e = new Element(key.Key);
				e.setText(v);
				rdbi.addContent(e);
			}
		}
		
		return xml;
	}
	
	public boolean isBlocked() {
		return blocked;
	}
	
	public void beginBlocking() {
		blocked = true;
	}
	
	public void endBlocking() {
		blocked = false;
		fireOnRefresh();
	}
	
	public void forceUpdateAll() {
		for (Iterator<CCDatabaseElement> it = iteratorElements(); it.hasNext();) {
			CCDatabaseElement el = it.next();
			el.forceUpdate();
		}
	}
	
	public void disconnectDatabase(boolean cleanShutdown) {
		database.disconnect(cleanShutdown);
	}

	public void reconnectDatabase() {
		database.reconnect();
		coverCache.init();
	}

	public CCEpisode getLastPlayedEpisode() {
		CCEpisode max = null;
		
		for (CCSeries ser : iteratorSeries()) {
			for (int i = 0; i < ser.getSeasonCount(); i++) {
				for (int j = 0; j < ser.getSeasonByArrayIndex(i).getEpisodeCount(); j++) {
					CCEpisode ep = ser.getSeasonByArrayIndex(i).getEpisodeByArrayIndex(j);
					
					if (max == null || (ep.isViewed() && ep.getViewedHistoryLastDateTime().isGreaterEqualsThan(max.getViewedHistoryLastDateTime()))) {
						max = ep;
					}
				}
			}
		}

		return max;
	}

	public boolean hasMovies() {
		return _cache.getBool(MovieListCache.HAS_MOVIES, null, ml->
		{
			return iteratorMovies().any();
		});
	}

	public boolean hasSeries() {
		return _cache.getBool(MovieListCache.HAS_SERIES, null, ml->
		{
			return iteratorSeries().any();
		});
	}

	public boolean hasElements() {
		return list.size() > 0;
	}

	public void testDatabaseVersion() {
		String real = database.getInformation_DBVersion();
		String expected = Main.DBVERSION;
		String name = database.getDBName();
		String type = database.getDBTypeName();
		
		if (! real.equals(Main.DBVERSION)) {
			CCLog.addFatalError(LocaleBundle.getFormattedString("LogMessage.WrongDatabaseVersion", real, expected)); //$NON-NLS-1$
		} else {
			CCLog.addInformation(LocaleBundle.getFormattedString("LogMessage.CorrectDatabaseVersion", name, type, expected, database.getInformation_DUUID())); //$NON-NLS-1$
		}
	}

	public String getDatabaseVersion() {
		return database.getInformation_DBVersion();
	}

	public void resetLocalDUUID() {
		database.resetInformation_DUUID();
		_cache.bust();
	}

	/** The recorded statistics time-series, oldest first; empty until a rebuild has run. */
	public List<CCStatSnapshot> readStatSnapshots() throws SQLException {
		return database.readStatSnapshots();
	}

	public void syncHistoryToHistoryDb() {
		database.syncHistoryToHistoryDb();
	}
	
	public boolean groupExists(String name) {
		for (CCGroup entry : databaseGroups) {
			if (entry.Name.equals(name)) return true;
		}
		return false;
	}

	public List<CCGroup> getGroupList() {
		return new ArrayList<>(databaseGroups);
	}

	public int getGroupCount() {
		return databaseGroups.size();
	}

	public List<CCGroup> getSortedGroupList() {
		ArrayList<CCGroup> gl =  new ArrayList<>(databaseGroups);
		
		Collections.sort(gl);
		
		return gl;
	}
	
	public CCGroup getOrCreateAndAddGroup(String name) {
		for (CCGroup g : databaseGroups) {
			if (g.Name.equals(name)) return g;
		}
		
		CCGroup g = CCGroup.create(name);

		_cache.bust();
		addGroup(g);
		
		return g;
	}
	
	public CCGroup getOrCreateAndAddGroup(CCGroup template) {
		for (CCGroup g : databaseGroups) {
			if (g.Name.equals(template.Name)) return g;
		}

		_cache.bust();
		addGroup(template);
		return template;
	}
	
	public CCGroup getGroupOrNull(String name) {
		if (name == null) return null;

		for (CCGroup entry : databaseGroups) {
			if (entry.Name.equals(name)) return entry;
		}
		
		return null;
	}

	public int getGroupIndex(CCGroup value) {
		int idx = 0;
		for (CCGroup key : databaseGroups) {
			if (key.equals(value)) return idx;
			idx++;
		}
		return -1;
	}

	public List<CCDatabaseElement> getInternalListCopy() {
		return new ArrayList<>(list);
	}

	public List<CCDatabaseElement> getDatabaseElementsbyGroup(CCGroup group) {
		return iteratorElements().filter(elem -> elem.getGroups().contains(group)).enumerate();
	}

	public void addGroup(CCGroup g) {
		databaseGroups.add(g);
		_cache.bust();
		
		database.addGroup(g.Name, g.Order, g.HexColor, g.DoSerialize, g.Parent, g.Visible);
	}

	public void addGroupInternal(CCGroup g) {
		databaseGroups.add(g);
		_cache.bust();
	}

	public CCGroupList addMissingGroups(CCGroupList grouplist) {
		
		List<CCGroup> r = new ArrayList<>();
		
		for (CCGroup g : grouplist) {
			r.add(getOrCreateAndAddGroup(g));
		}
		
		return CCGroupList.create(r);
	}

	public void updateGroup(CCGroup gOld, CCGroup gNew) {
		
		databaseGroups.remove(gOld);
		databaseGroups.add(gNew);
		
		if (gOld.Name.equals(gNew.Name)) {

			for (CCDatabaseElement el : new ArrayList<>(getDatabaseElementsbyGroup(gOld))) {
				// Only setGroupsInternal, no actual DB Update, we only want to update the CCGroup objects
				el.Groups.setFromMovieListWithoutDBUpdateOrCallback(el.getGroups().getRemove(gOld).getAdd(gNew));
			}

			database.updateGroup(gNew.Name, gNew.Order, gNew.HexColor, gNew.DoSerialize, gNew.Parent, gNew.Visible);
		} else {

			for (CCDatabaseElement el : new ArrayList<>(getDatabaseElementsbyGroup(gOld))) {
				el.Groups.setFromMovieListWithoutCallback(el.getGroups().getRemove(gOld).getAdd(gNew));
			}

			database.removeGroup(gOld.Name);
			database.addGroup(gNew.Name, gNew.Order, gNew.HexColor, gNew.DoSerialize, gNew.Parent, gNew.Visible);
		}

		_cache.bust();
	}

	public void removeGroup(CCGroup gOld) {
		
		databaseGroups.remove(gOld);

		for (CCDatabaseElement el : new ArrayList<>(getDatabaseElementsbyGroup(gOld))) {
			el.Groups.set(el.getGroups().getRemove(gOld));
		}
		
		database.removeGroup(gOld.Name);

		_cache.bust();
	}
	
	/**
	 * @return the persisted custom filters as (id, name, serialized-definition) tuples, ordered by their sort index
	 */
	public List<Tuple3<Integer, String, String>> getCustomFilterRows() {
		return database.getCustomFilterList();
	}

	/**
	 * Replaces all persisted custom filters with the given rows (id, sort, name, serialized-definition).
	 * Per-filter transaction-log entries are emitted separately via {@link #logCustomFilterAdded},
	 * {@link #logCustomFilterChanged} and {@link #logCustomFilterDeleted}.
	 */
	public void writeCustomFilterRows(List<Tuple4<Integer, Integer, String, String>> rows) {
		if (isReadonly()) {
			CCLog.addInformation(LocaleBundle.getString("LogMessage.OperationFailedDueToReadOnly")); //$NON-NLS-1$
			return;
		}

		database.clearCustomFilters();
		for (Tuple4<Integer, Integer, String, String> row : rows) {
			database.insertCustomFilter(row.Item1, row.Item2, row.Item3, row.Item4);
		}
	}

	public void logCustomFilterAdded(int id, String name, String newVal) {
		if (transactionLog != null) transactionLog.logFilterAdded(id, name, newVal);
	}

	public void logCustomFilterChanged(int id, String name, String oldVal, String newVal) {
		if (transactionLog != null) transactionLog.logFilterChanged(id, name, oldVal, newVal);
	}

	public void logCustomFilterDeleted(int id, String name, String oldVal) {
		if (transactionLog != null) transactionLog.logFilterDeleted(id, name, oldVal);
	}

	public boolean isInMemory() {
		return database.isInMemory();
	}

	public CCSeries getSeries(String title) {
		for (CCSeries ser : iteratorSeries()) {
			if (ser.Title.get().equals(title)) return ser;
		}
		
		return null;
	}

	public CCMovie getMovie(String title) {
		for (CCMovie mov : iteratorMovies()) {
			if (mov.Title.get().equals(title)) return mov;
		}
		
		return null;
	}

	public List<CCGroup> getSubGroups(CCGroup group) {
		return CCStreams.iterate(databaseGroups).filter(g -> g.Parent.equals(group.Name)).enumerate();
	}

	public PublicDatabaseInterface getInternalDatabaseDirectly() {
		return database.getInternalDatabaseAccess();
	}

	public CCDatabase getDatabaseForUnitTests() {
		return database;
	}

	public CCDatabaseHistory getHistory() {
		return database.getHistory();
	}

	public ICalculationCache getCache() {
		return _cache;
	}

	public boolean isReadonly() {
		return database.isReadonly();
	}

	public boolean databaseExists() {
		return database.exists();
	}

	public void sortByIDAfterInitialLoad() {
		// UUIDv7 sorts in creation order, so descending == newest first
		list.sort(Comparator.comparing((CCDatabaseElement e) -> e.ID.get()).reversed());
	}

	public Opt<ICCDatabaseStructureElement> getAny(CCUUID id) {
		for (var v : iteratorStructureElements())
		{
			if (v.getID().equals(id)) return Opt.of(v);
		}

		return Opt.empty();
	}

	public DriveMap getDriveMap() {
		return ccprops().getDriveMap();
	}

	public WebConnectionLayer getWebConnection() {
		return _webConn;
	}

	public List<CCMovie> getByZyklus(String zyklus) {
		return iteratorMovies().filter(m -> m.hasZyklus() && m.Zyklus.get().getTitle().equals(zyklus)).enumerate();
	}

	public <TType> void triggerMoviePropChangedListener(EProperty<TType> property, CCMovie elem, TType valueOld, TType valueNew) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> triggerMoviePropChangedListener(property, elem, valueOld, valueNew));
			return;
		}

		for (var pcl : propMovieChangedListener) pcl.invoke(property, elem, valueOld, valueNew);
	}

	public void addMoviePropChangeListener(Func4to0<IEProperty, CCMovie, Object, Object> l) {
		propMovieChangedListener.add(l);
	}

	public void removeMoviePropChangeListener(Func4to0<IEProperty, CCMovie, Object, Object> l) {
		propMovieChangedListener.remove(l);
	}

	public <TType> void triggerSeriesPropChangedListener(EProperty<TType> property, CCSeries elem, TType valueOld, TType valueNew) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> triggerSeriesPropChangedListener(property, elem, valueOld, valueNew));
			return;
		}

		for (var pcl : propSeriesChangedListener) pcl.invoke(property, elem, valueOld, valueNew);
	}

	public void addSeriesPropChangeListener(Func4to0<IEProperty, CCSeries, Object, Object> l) {
		propSeriesChangedListener.add(l);
	}

	public void removeSeriesPropChangeListener(Func4to0<IEProperty, CCSeries, Object, Object> l) {
		propSeriesChangedListener.remove(l);
	}

	public <TType> void triggerSeasonPropChangedListener(EProperty<TType> property, CCSeason elem, TType valueOld, TType valueNew) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> triggerSeasonPropChangedListener(property, elem, valueOld, valueNew));
			return;
		}

		for (var pcl : propSeasonChangedListener) pcl.invoke(property, elem, valueOld, valueNew);
	}

	public void addSeasonPropChangeListener(Func4to0<IEProperty, CCSeason, Object, Object> l) {
		propSeasonChangedListener.add(l);
	}

	public void removeSeasonPropChangeListener(Func4to0<IEProperty, CCSeason, Object, Object> l) {
		propSeasonChangedListener.remove(l);
	}

	public <TType> void triggerEpisodePropChangedListener(EProperty<TType> property, CCEpisode elem, TType valueOld, TType valueNew) {
		if (!EventQueue.isDispatchThread() && !CCLog.isUnitTest()) {
			SwingUtils.invokeLater(() -> triggerEpisodePropChangedListener(property, elem, valueOld, valueNew));
			return;
		}

		for (var pcl : propEpisodeChangedListener) pcl.invoke(property, elem, valueOld, valueNew);
	}

	public void addEpisodePropChangeListener(Func4to0<IEProperty, CCEpisode, Object, Object> l) {
		propEpisodeChangedListener.add(l);
	}

	public void removeEpisodePropChangeListener(Func4to0<IEProperty, CCEpisode, Object, Object> l) {
		propEpisodeChangedListener.remove(l);
	}

	public boolean isFirstLaunch() {
		return database.isFirstLaunch();
	}
}
