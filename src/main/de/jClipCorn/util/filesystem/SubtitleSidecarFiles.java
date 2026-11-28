package de.jClipCorn.util.filesystem;

import de.jClipCorn.features.log.CCLog;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * External subtitle files lying next to a video, named "<video-basename>.<ext>" or
 * "<video-basename>.<anything>.<ext>" (e.g. "Movie.eng.srt", "Movie.de.forced.srt").
 * jClipCorn does not track them - they only have to follow their video when it is moved.
 */
public final class SubtitleSidecarFiles {

	private static final Set<String> SUBTITLE_EXTENSIONS = Set.of("srt", "ass", "ssa", "vtt", "sub", "idx", "sup");

	private SubtitleSidecarFiles() { throw new InstantiationError(); }

	public static boolean isSubtitleFile(FSPath file) {
		return SUBTITLE_EXTENSIONS.contains(file.getExtension().toLowerCase());
	}

	public static List<FSPath> find(FSPath video) {
		var result = new ArrayList<FSPath>();

		var dir = video.getParent();
		if (!dir.directoryExists()) return result;

		var prefix = video.getFilenameWithoutExt() + ".";

		var files = dir.list().filter(FSPath::isFile).enumerate();

		for (var f : files) {
			if (!isSubtitleFile(f)) continue;
			if (!startsWithIgnoreCase(f.getFilenameWithExt(), prefix)) continue;
			if (belongsToLongerNamedSibling(f, prefix, files)) continue;
			result.add(f);
		}

		return result;
	}

	public static FSPath getTargetPath(FSPath oldVideo, FSPath subtitle, FSPath newVideo) {
		var suffix = subtitle.getFilenameWithExt().substring(oldVideo.getFilenameWithoutExt().length());
		return newVideo.getParent().append(newVideo.getFilenameWithoutExt() + suffix);
	}

	/**
	 * Moves the subtitles of oldVideo so they sit next to newVideo (call after or before moving the video itself).
	 * Never overwrites an existing file. Returns false if at least one subtitle could not be moved.
	 */
	public static boolean moveAlong(FSPath oldVideo, FSPath newVideo) {
		if (oldVideo.equalsOnFilesystem(newVideo)) return true;

		var ok = true;
		for (var sub : find(oldVideo)) {
			var target = getTargetPath(oldVideo, sub, newVideo);
			if (sub.equalsOnFilesystem(target)) continue;

			if (target.exists()) {
				CCLog.addWarning("Could not move subtitle '" + sub + "' to '" + target + "' (target already exists)"); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				ok = false;
				continue;
			}

			try {
				SimpleFileUtils.moveWithProgress(sub, target, (v, m) -> {});
			} catch (Exception e) {
				CCLog.addWarning("Could not move subtitle '" + sub + "' to '" + target + "'", e); //$NON-NLS-1$ //$NON-NLS-2$ //$NON-NLS-3$
				ok = false;
			}
		}
		return ok;
	}

	// "Foo.Bar.eng.srt" next to "Foo.mkv" and "Foo.Bar.mkv" belongs to "Foo.Bar.mkv", not to "Foo.mkv"
	private static boolean belongsToLongerNamedSibling(FSPath subtitle, String prefix, List<FSPath> siblings) {
		var name = subtitle.getFilenameWithExt();
		for (var s : siblings) {
			if (isSubtitleFile(s)) continue;
			var otherPrefix = s.getFilenameWithoutExt() + ".";
			if (otherPrefix.length() <= prefix.length()) continue;
			if (startsWithIgnoreCase(name, otherPrefix)) return true;
		}
		return false;
	}

	private static boolean startsWithIgnoreCase(String str, String prefix) {
		return str.regionMatches(true, 0, prefix, 0, prefix.length());
	}
}
