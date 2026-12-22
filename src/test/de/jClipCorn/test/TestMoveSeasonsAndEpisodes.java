package de.jClipCorn.test;

import de.jClipCorn.database.CCMovieList;
import de.jClipCorn.database.databaseElement.CCEpisode;
import de.jClipCorn.database.databaseElement.CCSeason;
import de.jClipCorn.database.databaseElement.CCSeries;
import de.jClipCorn.database.databaseElement.columnTypes.CCUserScore;
import de.jClipCorn.util.datatypes.CCUUID;
import junitparams.JUnitParamsRunner;
import junitparams.Parameters;
import org.junit.Test;
import org.junit.runner.RunWith;

import java.util.List;

import static org.junit.Assert.*;

@SuppressWarnings("nls")
@RunWith(JUnitParamsRunner.class)
public class TestMoveSeasonsAndEpisodes extends ClipCornBaseTest {

	private CCSeries createSeries(CCMovieList ml, String title, String... seasons) throws Exception {
		var ser = ml.createNewSeries(s -> s.Title.set(title));
		for (var name : seasons) ser.createNewSeason(s -> s.Title.set(name));
		return ser;
	}

	private void addEpisodes(CCSeason season, int... numbers) throws Exception {
		for (int n : numbers) {
			season.createNewEpisode(e -> {
				e.Title.set(season.getTitle() + " #" + n);
				e.EpisodeNumber.set(n);
				e.Length.set(20);
			});
		}
	}

	private List<Integer> numbers(CCSeason s) {
		return s.iteratorEpisodes().map(CCEpisode::getEpisodeNumber).toList();
	}

	private List<String> titles(CCSeries s) {
		return s.iteratorSeasons().map(CCSeason::getTitle).toList();
	}

	private CCSeason findSeason(CCMovieList ml, CCUUID id) {
		return ml.iteratorSeasons().filter(s -> s.getID().equals(id)).firstOrNull();
	}

	private CCEpisode findEpisode(CCMovieList ml, CCUUID id) {
		return ml.iteratorEpisodes().filter(e -> e.getID().equals(id)).firstOrNull();
	}

	@Test
	public void testMoveSeason() throws Exception {
		var ml = createEmptyDB();
		ml.markLoadedForUnitTests(); // the caches are only active on a loaded movielist

		var a = createSeries(ml, "A", "01", "02");
		var b = createSeries(ml, "B", "01", "03");
		var season = a.getSeasonByArrayIndex(1);
		addEpisodes(a.getSeasonByArrayIndex(0), 1);
		addEpisodes(season, 1, 2, 3);
		season.Score.set(CCUserScore.RATING_IV);

		assertEquals(4, a.getEpisodeCount());
		assertEquals(80, a.getLength());
		assertEquals(0, b.getEpisodeCount());
		assertEquals(0, b.getLength());

		assertTrue(ml.moveSeason(season, b));

		for (int i = 0; i < 2; i++) {
			assertEquals(List.of("01"), titles(a));
			assertEquals(List.of("01", "02", "03"), titles(b));
			assertSame(b, season.getSeries());
			assertEquals(1, a.getEpisodeCount());
			assertEquals(20, a.getLength());
			assertEquals(3, b.getEpisodeCount());
			assertEquals(60, b.getLength());
			assertEquals(CCUserScore.RATING_IV, season.Score.get());
			assertEquals(List.of(1, 2, 3), numbers(season));

			if (i == 0) {
				ml.forceReconnectAndReloadForTests();
				a = ml.findDatabaseSeries(a.getID());
				b = ml.findDatabaseSeries(b.getID());
				season = findSeason(ml, season.getID());
			}
		}
	}

	@Test
	@Parameters({ "false", "true" })
	public void testMoveEpisodes(boolean sameSeries) throws Exception {
		var ml = createEmptyDB();
		ml.markLoadedForUnitTests();

		var a = createSeries(ml, "A", "01", "02");
		var b = createSeries(ml, "B", "01");
		var source = a.getSeasonByArrayIndex(0);
		var target = sameSeries ? a.getSeasonByArrayIndex(1) : b.getSeasonByArrayIndex(0);
		addEpisodes(source, 1, 2, 3, 4);
		addEpisodes(target, 1, 5);

		var ep = source.getEpisodeByNumber(3);
		ep.Score.set(CCUserScore.RATING_IV);

		assertEquals(80, source.getLength());
		assertEquals(40, target.getLength());

		assertTrue(ml.moveEpisodes(List.of(source.getEpisodeByNumber(2), ep), target));

		for (int i = 0; i < 2; i++) {
			assertEquals(List.of(1, 4), numbers(source));
			assertEquals(List.of(1, 2, 3, 5), numbers(target));
			assertSame(target, ep.getSeason());
			assertEquals(40, source.getLength());
			assertEquals(80, target.getLength());
			assertEquals(sameSeries ? 6 : 2, source.getSeries().getEpisodeCount());
			assertEquals(sameSeries ? 6 : 4, target.getSeries().getEpisodeCount());
			assertEquals(CCUserScore.RATING_IV, ep.Score.get());

			if (i == 0) {
				ml.forceReconnectAndReloadForTests();
				source = findSeason(ml, source.getID());
				target = findSeason(ml, target.getID());
				ep = findEpisode(ml, ep.getID());
			}
		}
	}

	@Test
	public void testMoveAllEpisodesViaLiveList() throws Exception {
		var ml = createEmptyDB();

		var a = createSeries(ml, "A", "01", "02");
		var source = a.getSeasonByArrayIndex(0);
		var target = a.getSeasonByArrayIndex(1);
		addEpisodes(source, 1, 2, 3);

		assertTrue(ml.moveEpisodes(source.getEpisodeList(), target));

		assertTrue(source.isEmpty());
		assertEquals(List.of(1, 2, 3), numbers(target));
	}

	@Test
	public void testMoveToCurrentParentIsNoOp() throws Exception {
		var ml = createEmptyDB();

		var a = createSeries(ml, "A", "01");
		var season = a.getSeasonByArrayIndex(0);
		addEpisodes(season, 1, 2);

		assertTrue(ml.moveSeason(season, a));
		assertTrue(ml.moveEpisodes(season.getEpisodeList(), season));

		assertEquals(List.of("01"), titles(a));
		assertEquals(List.of(1, 2), numbers(season));
	}

	@Test
	public void testMoveUpdatesNfoFiles() throws Exception {
		var ml = createSeededDB();
		ml.ccprops().PROP_NFO_CREATE_SERIES.setValue(true);
		ml.ccprops().PROP_NFO_AUTO_CREATE_SERIES.setValue(true);

		var source = ml.iteratorSeries().firstOrNull();
		var season = source.getSeasonByArrayIndex(1);
		var target = createSeries(ml, "B", "01", "02", "03");

		var ep = season.getEpisodeByArrayIndex(0);
		var episodeNfo = ep.Part.get().toFSPath(ml).replaceExtension("nfo");
		var seasonNfo  = episodeNfo.getParent().append("season.nfo");

		assertTrue(ml.moveSeason(season, target));

		assertTrue(episodeNfo.exists());
		assertTrue(episodeNfo.readAsUTF8TextFile().contains("<season>" + season.getIndexForCreatedFolderStructure() + "</season>"));
		assertTrue(seasonNfo.readAsUTF8TextFile().contains(season.getID().toString()));

		// the files stay in place, so the season.nfo now has to describe the target season
		var target01 = target.getSeasonByArrayIndex(0);
		assertTrue(ml.moveEpisodes(season.getEpisodeList(), target01));

		assertTrue(episodeNfo.readAsUTF8TextFile().contains("<season>" + target01.getIndexForCreatedFolderStructure() + "</season>"));
		assertTrue(seasonNfo.readAsUTF8TextFile().contains(target01.getID().toString()));
	}
}
