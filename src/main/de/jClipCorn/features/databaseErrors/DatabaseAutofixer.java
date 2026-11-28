package de.jClipCorn.features.databaseErrors;

import de.jClipCorn.database.CCMovieList;
import de.jClipCorn.database.covertab.CCCoverData;
import de.jClipCorn.database.covertab.ICoverCache;
import de.jClipCorn.database.databaseElement.*;
import de.jClipCorn.database.databaseElement.columnTypes.*;
import de.jClipCorn.features.log.CCLog;
import de.jClipCorn.features.nfo.EpisodeNFOWriter;
import de.jClipCorn.features.nfo.MovieNFOWriter;
import de.jClipCorn.features.nfo.SeasonNFOWriter;
import de.jClipCorn.features.nfo.SeriesNFOWriter;
import de.jClipCorn.gui.localization.LocaleBundle;
import de.jClipCorn.util.datatypes.Opt;
import de.jClipCorn.util.datatypes.Tuple;
import de.jClipCorn.util.datetime.CCDateTime;
import de.jClipCorn.util.filesystem.CCPath;
import de.jClipCorn.util.filesystem.FSPath;
import de.jClipCorn.util.filesystem.FilesystemUtils;
import de.jClipCorn.util.filesystem.SubtitleSidecarFiles;
import de.jClipCorn.util.helper.ImageUtilities;
import de.jClipCorn.util.helper.ChecksumHelper;
import de.jClipCorn.util.helper.MediaInfoHelper;
import de.jClipCorn.util.Str;
import de.jClipCorn.util.helper.ThreadUtils;
import de.jClipCorn.util.listener.DoubleProgressCallbackListener;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;

public class DatabaseAutofixer {
	// Tries to fix all errors in {@code toFix} (using {@code contextList} to decide fixability).
	// Returns the list of successfully fixed errors and whether every fixable error was fixed.
	public static Tuple<List<DatabaseError>, Boolean> fixErrors(CCMovieList ml, List<DatabaseError> contextList, List<DatabaseError> toFix, DoubleProgressCallbackListener pcl) {
		ml.getDriveMap().tryWait();

		pcl.setMaxAndResetValueBoth(toFix.size(), 1);

		List<DatabaseError> fixed = new ArrayList<>();
		boolean fullsuccess = true;

		for (int i = 0; i < toFix.size(); i++) {
			if (pcl.isCancelled()) break; // current action has finished, cancel before starting the next one

			DatabaseError error = toFix.get(i);

			pcl.setValueBoth(i, 0, LocaleBundle.getFormattedString("CheckDatabaseDialog.Autofix.progress", error.getType().toString(), error.getElement1Name()), Str.Empty); //$NON-NLS-1$

			if (! canFix(contextList, error)) continue;

			boolean succval = error.autoFix();
			ThreadUtils.safeSleep(5000);

			if (succval) {
				fixed.add(error);
			} else {
				CCLog.addWarning(LocaleBundle.getFormattedString("CheckDatabaseDialog.Autofix.problem", error.getErrorString(), error.getElement1Name())); //$NON-NLS-1$
				fullsuccess = false;
			}
		}

		pcl.reset();

		return Tuple.Create(fixed, fullsuccess);
	}
	
	private static List<DatabaseError> getAllWithSameElement(List<DatabaseError> list, DatabaseError element) {
		List<DatabaseError> result = new ArrayList<>();
		
		for (int i = 0; i < list.size(); i++) {
			if (list.get(i).elementsEquals(element)) {
				result.add(list.get(i));
			}
		}
		
		return result;
	}
	
	public static boolean canFix(List<DatabaseError> list, List<DatabaseError> error) {
		for (DatabaseError err : error) {
			if (! canFix(list, err)) return false;
		}
		
		return true;
	}
	
	public static boolean canFix(List<DatabaseError> list, DatabaseError error) {
		if (! error.isAutoFixable()) { // Test if this File is Fixable
			return false;
		}
		
		List<DatabaseError> errlist = getAllWithSameElement(list, error); // Test if all Errors with this File are Fixable
		
		boolean succ = true;
		for (int j = 0; j < errlist.size(); j++) {
			DatabaseError lerror = errlist.get(j);
			succ &= lerror.isAutoFixable();
		}
		
		if (! succ) {
			return false;
		}
		
		return true;
	}

	public static boolean fixError_Duplicate_Genre(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCDatabaseElement elem) {
			CCGenreList ls = CCGenreList.EMPTY;
			
			boolean[] already_used = new boolean[256];
			for (int i = 0; i < CCGenreList.getMaxListSize(); i++) {
				CCGenre g = elem.Genres.get().getGenre(i);
				
				if (! (g.isEmpty() || already_used[g.asInt()])) {
					ls = ls.getTryAddGenre(g);
					
					already_used[g.asInt()] = true;
				}
			}
			
			elem.Genres.set(ls);
			
			return true;
		}
		
		return false;
	}
	
	public static boolean fixError_Incontinous_Genrelist(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCDatabaseElement elem) {
			CCGenreList ls = CCGenreList.EMPTY;
			
			for (int i = 0; i < CCGenreList.getMaxListSize(); i++) {
				if (! elem.Genres.get().getGenre(i).isEmpty()) {
					ls = ls.getTryAddGenre(elem.Genres.get().getGenre(i));
				}
			}
			
			elem.Genres.set(ls);
			
			return true;
		}
		
		return false;
	}
	
	public static boolean fixError_Wrong_Filesize(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie) {
			CCFileSize size = CCFileSize.ZERO;
			for (int i = 0; i < ((CCMovie) err.getElement1()).getPartcount(); i++) {
				size = CCFileSize.add(size, ((CCMovie) err.getElement1()).Parts.get(i).toFSPath(ml).filesize());
			}
			
			if (size.getBytes() == 0) {
				return false;
			}
			
			((CCMovie) err.getElement1()).FileSize.set(size);
			
			return true;
		} else if (err.getElement1() instanceof CCSeries) {
			return false;
		} else if (err.getElement1() instanceof CCSeason) {
			return false;
		} else if (err.getElement1() instanceof CCEpisode) {
			var size = ((CCEpisode) err.getElement1()).getPart().toFSPath(ml).filesize();

			if (size.getBytes() == 0) {
				return false;
			}
			
			((CCEpisode)err.getElement1()).FileSize.set(size);
			
			return true;
		}
		
		return false;
	}
	
	public static boolean fixError_Incontinous_Parts(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie) {
			List<CCPath> parts = new ArrayList<>();
			
			for (int i = 0; i < ((CCMovie)err.getElement1()).getPartcount(); i++) {
				if (! ((CCMovie)err.getElement1()).Parts.get(i).isEmpty()) {
					parts.add(((CCMovie)err.getElement1()).Parts.get(i));
				}
			}
			
			for (int i = 0; i < CCMovie.PARTCOUNT_MAX; i++) {
				((CCMovie)err.getElement1()).Parts.reset(i);
			}
			
			for (int i = 0; i < parts.size(); i++) {
				((CCMovie)err.getElement1()).Parts.set(i, parts.get(i));
			}
			
			return true;
		} else if (err.getElement1() instanceof CCSeries) {
			return false;
		} else if (err.getElement1() instanceof CCSeason) {
			return false;
		} else if (err.getElement1() instanceof CCEpisode) {
			return false;
		}
		
		return false;
	}
	
	public static boolean fixError_Format_Not_Found(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie) {
			CCFileFormat fmt = CCFileFormat.getMovieFormat(((CCMovie)err.getElement1()).Parts.get(0).getExtension());
			if (fmt != null) {
				((CCMovie)err.getElement1()).Format.set(fmt);
				return true;
			} else {
				return false;
			}
		} else if (err.getElement1() instanceof CCSeries) {
			return false;
		} else if (err.getElement1() instanceof CCSeason) {
			return false;
		} else if (err.getElement1() instanceof CCEpisode) {
			((CCEpisode)err.getElement1()).Format.set(CCFileFormat.getMovieFormat(((CCEpisode)err.getElement1()).getPart().getExtension()));
			return true;
		}
		
		return false;
	}
	
	public static boolean fixError_Not_Trimmed(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie) {
			((CCMovie)err.getElement1()).Title.set(((CCMovie)err.getElement1()).getTitle().trim());
			((CCMovie)err.getElement1()).Zyklus.setTitle(((CCMovie)err.getElement1()).getZyklus().getTitle().trim());
			return true;
		} else if (err.getElement1() instanceof CCSeries) {
			((CCSeries)err.getElement1()).Title.set(((CCSeries)err.getElement1()).getTitle().trim());
			return true;
		} else if (err.getElement1() instanceof CCSeason) {
			((CCSeason)err.getElement1()).Title.set(((CCSeason)err.getElement1()).getTitle().trim());
			return true;
		} else if (err.getElement1() instanceof CCEpisode) {
			((CCEpisode)err.getElement1()).Title.set(((CCEpisode)err.getElement1()).getTitle().trim());
			return true;
		}
		
		return false;
	}
	
	public static boolean fixError_Wrong_Filename(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie mov) {

			for (int i = 0; i < mov.getPartcount(); i++) {
				var actulalPath = mov.Parts.get(i).toFSPath(ml);
				if (! actulalPath.exists()) return false;

				var expectedPath = mov.generateExpectedAbsolutePath(i);
				// generateExpectedAbsolutePath returns Empty when no (valid) movie root is configured -
				// never move files to a bogus location in that case.
				if (expectedPath.isEmpty()) return false;

				// Create parent directories if needed
				expectedPath.getParent().mkdirsSafe();

				var oldNFO = mov.NfoPath;
				var oldCov = mov.NfoCoverPath;

				boolean succ = actulalPath.renameToSafe(expectedPath);
				if (! succ) return false; // the file is still at the old location - do not repoint the database at it

				SubtitleSidecarFiles.moveAlong(actulalPath, expectedPath);

				mov.setPartWithoutClearingChecksums(i, CCPath.createFromFSPath(expectedPath, ml)); // file moved, content unchanged -> keep checksums

				// derive the new NFO/cover paths AFTER Parts is updated (MovieNFOWriter reads mov.Parts)
				var newNFO = MovieNFOWriter.getNFOPath(mov);
				var newCov = MovieNFOWriter.getPosterPath(mov);

				if (!oldNFO.isEmpty() && !oldNFO.equalsOnFilesystem(newNFO) && oldNFO.exists() && !newNFO.exists()) {
					boolean succ2 = oldNFO.renameToSafe(newNFO);
					if (! succ2) return false;
					mov.NfoPath = newNFO;
				}

				if (!oldCov.isEmpty() && !oldCov.equalsOnFilesystem(newCov) && oldCov.exists() && !newCov.exists()) {
					boolean succ3 = oldCov.renameToSafe(newCov);
					if (! succ3) return false;
					mov.NfoCoverPath = newCov;
				}
			}

			MediaInfoHelper.refreshMediaInfoFileDates(ml, mov);

			return true;
		} else if (err.getElement1() instanceof CCSeries) {
			return false;
		} else if (err.getElement1() instanceof CCSeason) {
			return false;
		} else if (err.getElement1() instanceof CCEpisode) {
			return false;
		}

		return false;
	}

	public static boolean fixError_Invalid_Series_Structure(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCEpisode episode) {

			var actualPath = episode.getPart().toFSPath(ml);
			if (! actualPath.exists()) return false;

			var expectedPath = episode.getPathForCreatedFolderstructure();
			// getPathForCreatedFolderstructure returns null when no (valid) series root is configured -
			// never move files to a bogus location in that case.
			if (expectedPath == null || expectedPath.isEmpty()) return false;

			if (actualPath.equalsOnFilesystem(expectedPath)) return true; // already correct

			// never clobber a different existing file at the target
			if (expectedPath.exists()) return false;

			// Create parent directories if needed
			expectedPath.getParent().mkdirsSafe();

			var oldNFO = episode.NfoPath;

			boolean succ = actualPath.renameToSafe(expectedPath);
			if (! succ) return false;
			SubtitleSidecarFiles.moveAlong(actualPath, expectedPath);
			episode.setPartWithoutClearingChecksums(CCPath.createFromFSPath(expectedPath, ml)); // file moved, content unchanged -> keep checksums

			MediaInfoHelper.refreshMediaInfoFileDates(ml, episode);

			// derive the new NFO path AFTER Part is updated (EpisodeNFOWriter.getNFOPath reads episode.Part)
			var newNFO = EpisodeNFOWriter.getNFOPath(episode);

			if (!oldNFO.isEmpty() && !oldNFO.equalsOnFilesystem(newNFO) && oldNFO.exists() && !newNFO.exists()) {
				boolean succ2 = oldNFO.renameToSafe(newNFO);
				if (! succ2) return false;
				episode.NfoPath = newNFO;
			}

			return true;
		}

		return false; // CCSeries/CCSeason never carry this error (episode-only validation)
	}

	public static boolean fixError_Impossible_WatchNever(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof ICCTaggedElement elem) {
			elem.tags().set(CCSingleTag.TAG_WATCH_NEVER, false);
			return true;
		}

		return false;
	}

	public static boolean fixError_Impossible_WatchCancelled(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof ICCTaggedElement elem) {
			elem.tags().set(CCSingleTag.TAG_WATCH_CANCELLED, false);
			return true;
		}

		return false;
	}

	public static boolean fixError_MissingHistory(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie mov) {

			if (! mov.isViewed()) return false;
			if (mov.ViewedHistory.get().any()) return false;
			
			mov.ViewedHistory.add(CCDateTime.getUnspecified());

			return true;
		} else if (err.getElement1() instanceof CCSeries) {
			return false;
		} else if (err.getElement1() instanceof CCSeason) {
			return false;
		} else if (err.getElement1() instanceof CCEpisode epi) {

			if (! epi.isViewed()) return false;
			if (epi.ViewedHistory.get().any()) return false;
			
			epi.addToViewedHistory(CCDateTime.getUnspecified());

			return true;
		}
		
		return false;
	}

	public static boolean fixError_CoverTooSmall(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie mov) {

			BufferedImage cover = mov.getCover();
			cover = ImageUtilities.resizeCoverImageForStorage(cover, ml.ccprops());
			mov.setCover(cover);

			return true;
		} else if (err.getElement1() instanceof CCSeries ser) {

			BufferedImage cover = ser.getCover();
			cover = ImageUtilities.resizeCoverImageForStorage(cover, ml.ccprops());
			ser.setCover(cover);

			return true;
		} else if (err.getElement1() instanceof CCSeason sea) {

			BufferedImage cover = sea.getCover();
			cover = ImageUtilities.resizeCoverImageForStorage(cover, ml.ccprops());
			sea.setCover(cover);

			return true;
		} else if (err.getElement1() instanceof CCEpisode) {
			return false;
		}
		
		return false;
	}

	public static boolean fixError_CoverTooBig(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie mov) {

			BufferedImage cover = mov.getCover();
			cover = ImageUtilities.resizeCoverImageForStorage(cover, ml.ccprops());
			mov.setCover(cover);

			return true;
		} else if (err.getElement1() instanceof CCSeries ser) {

			BufferedImage cover = ser.getCover();
			cover = ImageUtilities.resizeCoverImageForStorage(cover, ml.ccprops());
			ser.setCover(cover);

			return true;
		} else if (err.getElement1() instanceof CCSeason sea) {

			BufferedImage cover = sea.getCover();
			cover = ImageUtilities.resizeCoverImageForStorage(cover, ml.ccprops());
			sea.setCover(cover);

			return true;
		} else if (err.getElement1() instanceof CCEpisode) {
			return false;
		}
		
		return false;
	}

	public static boolean fixError_UnusedGroup(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCGroup) {

			ml.removeGroup((CCGroup)err.getElement1());
			return true;
		}

		return false;
	}

	public static boolean fixError_NonNormalizedPath(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCEpisode) {

			var pold = ((CCEpisode)err.getElement1()).getPart();
			var pnew = CCPath.createFromFSPath(pold.toFSPath(ml), ml);

			if (pold.equals(pnew)) return false;

			((CCEpisode)err.getElement1()).setPartWithoutClearingChecksums(pnew); // only the path repr is normalized, same file -> keep checksums

			return true;
		} else if (err.getElement1() instanceof CCMovie) {
			for (int i = 0; i < ((CCMovie)err.getElement1()).getPartcount(); i++) {
				var pold = ((CCMovie)err.getElement1()).Parts.get(i);
				var pnew = CCPath.createFromFSPath(pold.toFSPath(ml), ml);

				if (pold.equals(pnew)) continue;

				((CCMovie)err.getElement1()).setPartWithoutClearingChecksums(i, pnew); // only the path repr is normalized, same file -> keep checksums
				return true;
			}

			return false;
		}

		return false;
	}

	public static boolean fixError_MediaInfoFilesizeMismatch(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof ICCPlayableElement elem) {
			var mi = elem.mediaInfo().get();

			long fsz = 0;
			for (var p : elem.getParts()) {
				var f = p.toFSPath(ml);
				if (!f.exists()) return false;
				fsz += f.filesize().getBytes();
			}

			if (mi.Filesize.isEmpty() || fsz != mi.Filesize.map(CCFileSize::getBytes).get()) return false;

			elem.fileSize().set(fsz);
			return true;
		}

		return false;
	}

	public static boolean fixError_InvalidCharacters(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie elem)
		{

			var newtitle  = DatabaseStringNormalization.fixInvalidCharacters(elem.getTitle());
			if (!newtitle.equals(elem.getTitle())) { elem.Title.set(newtitle); return true; }

			var newzyklus = DatabaseStringNormalization.fixInvalidCharacters(elem.getZyklus().getTitle());
			if (!newzyklus.equals(elem.getZyklus().getTitle())) { elem.Zyklus.setTitle(newzyklus); return true; }
		}
		else if (err.getElement1() instanceof CCSeries elem)
		{

			var newtitle  = DatabaseStringNormalization.fixInvalidCharacters(elem.getTitle());
			if (!newtitle.equals(elem.getTitle())) { elem.Title.set(newtitle); return true; }
		}
		else if (err.getElement1() instanceof CCSeason elem)
		{

			var newtitle  = DatabaseStringNormalization.fixInvalidCharacters(elem.getTitle());
			if (!newtitle.equals(elem.getTitle())) { elem.Title.set(newtitle); return true; }
		}
		else if (err.getElement1() instanceof CCEpisode elem)
		{

			var newtitle  = DatabaseStringNormalization.fixInvalidCharacters(elem.getTitle());
			if (!newtitle.equals(elem.getTitle())) { elem.Title.set(newtitle); return true; }
		}

		return false;
	}

	public static boolean fixError_MediaInfoCDate(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof ICCPlayableElement elem) {

			try {
				BasicFileAttributes attr = elem.getParts().get(0).toFSPath(ml).readFileAttr();

				var cdate = attr.creationTime().toMillis();

				elem.mediaInfo().CDate.set(Opt.of(cdate));
				return true;

			} catch (IOException ex) {
				return false;
			}
		}

		return false;
	}

	public static boolean fixError_MediaInfoMDate(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof ICCPlayableElement elem) {

			try {
				BasicFileAttributes attr = elem.getParts().get(0).toFSPath(ml).readFileAttr();

				var mdate = attr.lastModifiedTime().toMillis();

				elem.mediaInfo().MDate.set(Opt.of(mdate));
				return true;

			} catch (IOException ex) {
				return false;
			}
		}

		return false;
	}

	public static boolean fixError_EmptyDirectory(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof FSPath dir) {

			if (!FilesystemUtils.isEmptyDirectories(dir, 5, true)) return false;

			return FilesystemUtils.deleteEmptyDirectory(dir);
		}

		return false;
	}

	public static boolean fixError_OrphanedFile(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof FSPath path) {
			if (!path.exists()) return true;
			return path.deleteSafe();
		}
		return false;
	}

	public static boolean fixError_NFO(CCMovieList ml, DatabaseError err) {
		try {
			if (err.getElement1() instanceof CCMovie mov) {

				FSPath nfoPath = MovieNFOWriter.getNFOPath(mov);
				if (nfoPath.isEmpty()) return false;

				String content = MovieNFOWriter.generateNFO(mov);
				nfoPath.writeAsUTF8TextFile(content);

				copyCoverToPath(ml.getCoverCache(), mov.getCoverInfo(), MovieNFOWriter.getPosterPath(mov));

				return true;
			} else if (err.getElement1() instanceof CCSeries ser) {

				FSPath nfoPath = SeriesNFOWriter.getNFOPath(ser);
				if (nfoPath.isEmpty()) return false;

				String content = SeriesNFOWriter.generateNFO(ser);
				nfoPath.writeAsUTF8TextFile(content);

				ICoverCache coverCache = ml.getCoverCache();
				copyCoverToPath(coverCache, ser.getCoverInfo(), SeriesNFOWriter.getPosterPath(ser));
				for (int i = 0; i < ser.getSeasonCount(); i++) {
					CCSeason sea = ser.getSeasonByArrayIndex(i);
					FSPath seasonPosterPath = SeasonNFOWriter.getPosterPath(ser, sea);
					if (!seasonPosterPath.isEmpty()) {
						copyCoverToPath(coverCache, sea.getCoverInfo(), seasonPosterPath);
					}
				}

				return true;
			} else if (err.getElement1() instanceof CCSeason sea) {

				FSPath nfoPath = SeasonNFOWriter.getNFOPath(sea.getSeries(), sea);
				if (nfoPath.isEmpty()) return false;

				String content = SeasonNFOWriter.generateNFO(sea.getSeries(), sea);
				nfoPath.writeAsUTF8TextFile(content);

				copyCoverToPath(ml.getCoverCache(), sea.getCoverInfo(), SeasonNFOWriter.getPosterPath(sea.getSeries(), sea));

				return true;
			} else if (err.getElement1() instanceof CCEpisode epi) {

				FSPath nfoPath = EpisodeNFOWriter.getNFOPath(epi);
				if (nfoPath.isEmpty()) return false;

				String content = EpisodeNFOWriter.generateNFO(epi);
				nfoPath.writeAsUTF8TextFile(content);

				return true;
			}
		} catch (IOException e) {
			return false;
		}

		return false;
	}

	@SuppressWarnings("nls")
	public static boolean fixError_ChecksumMissing(CCMovieList ml, DatabaseError err) {
		if (err.getElement1() instanceof CCMovie mov) {
			try {
				var crc32arr  = new org.json.JSONArray();
				var md5arr    = new org.json.JSONArray();
				var sha256arr = new org.json.JSONArray();
				var sha512arr = new org.json.JSONArray();

				for (int i = 0; i < mov.getPartcount(); i++) {
					var path = mov.Parts.get(i).toFSPath(ml);
					if (!path.exists()) return false;
					var result = ChecksumHelper.computeAllChecksums(path);
					crc32arr.put(result.CRC32);
					md5arr.put(result.MD5);
					sha256arr.put(result.SHA256);
					sha512arr.put(result.SHA512);
				}

				mov.beginUpdating();
				mov.ChecksumCRC32.set(Opt.of(crc32arr.toString()));
				mov.ChecksumMD5.set(Opt.of(md5arr.toString()));
				mov.ChecksumSHA256.set(Opt.of(sha256arr.toString()));
				mov.ChecksumSHA512.set(Opt.of(sha512arr.toString()));
				mov.endUpdating();
				return true;
			} catch (IOException e) {
				return false;
			}
		} else if (err.getElement1() instanceof CCEpisode epi) {
			try {
				var path = epi.Part.get().toFSPath(ml);
				if (!path.exists()) return false;
				var result = ChecksumHelper.computeAllChecksums(path);

				epi.beginUpdating();
				epi.ChecksumCRC32.set(Opt.of(result.CRC32));
				epi.ChecksumMD5.set(Opt.of(result.MD5));
				epi.ChecksumSHA256.set(Opt.of(result.SHA256));
				epi.ChecksumSHA512.set(Opt.of(result.SHA512));
				epi.endUpdating();
				return true;
			} catch (IOException e) {
				return false;
			}
		}
		return false;
	}

	private static void copyCoverToPath(ICoverCache coverCache, CCCoverData coverData, FSPath targetPath) throws IOException {
		if (coverData == null) return;
		if (targetPath.isEmpty()) return;

		FSPath coverPath = coverCache.getFilepath(coverData);
		if (coverPath.isEmpty() || !coverPath.exists()) return;

		Files.copy(coverPath.toPath(), targetPath.toPath(), StandardCopyOption.REPLACE_EXISTING);
	}
}
