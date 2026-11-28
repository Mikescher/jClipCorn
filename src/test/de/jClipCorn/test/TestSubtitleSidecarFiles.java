package de.jClipCorn.test;

import de.jClipCorn.util.filesystem.FSPath;
import de.jClipCorn.util.filesystem.SubtitleSidecarFiles;
import org.junit.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

@SuppressWarnings("nls")
public class TestSubtitleSidecarFiles extends ClipCornBaseTest {

	private FSPath touch(FSPath dir, String name) throws Exception {
		var f = dir.append(name);
		f.writeAsUTF8TextFile("x");
		return f;
	}

	@Test
	public void testFind() throws Exception {
		var dir = createAutocleanedDir("subs_find");

		var video = touch(dir, "DC Showcase I - The Spectre [[DCU Animated]] [ENG].mkv");
		touch(dir, "DC Showcase I - The Spectre [[DCU Animated]] [ENG].eng.srt");
		touch(dir, "DC Showcase I - The Spectre [[DCU Animated]] [ENG].srt");
		touch(dir, "DC Showcase I - The Spectre [[DCU Animated]] [ENG].de.forced.ass");
		touch(dir, "DC Showcase I - The Spectre [[DCU Animated]] [ENG].nfo");
		touch(dir, "Other.eng.srt");

		Set<String> found = SubtitleSidecarFiles.find(video).stream().map(FSPath::getFilenameWithExt).collect(Collectors.toSet());

		assertEquals(Set.of(
				"DC Showcase I - The Spectre [[DCU Animated]] [ENG].eng.srt",
				"DC Showcase I - The Spectre [[DCU Animated]] [ENG].srt",
				"DC Showcase I - The Spectre [[DCU Animated]] [ENG].de.forced.ass"), found);
	}

	@Test
	public void testFindIgnoresSubtitlesOfLongerNamedSibling() throws Exception {
		var dir = createAutocleanedDir("subs_sibling");

		var video1 = touch(dir, "Movie (Part 1).mkv");
		touch(dir, "Movie (Part 1).eng.srt");
		touch(dir, "Movie (Part 10).eng.srt");

		var foo = touch(dir, "Foo.mkv");
		touch(dir, "Foo.Bar.mkv");
		touch(dir, "Foo.Bar.eng.srt");
		touch(dir, "Foo.eng.srt");

		assertEquals(Set.of("Movie (Part 1).eng.srt"), SubtitleSidecarFiles.find(video1).stream().map(FSPath::getFilenameWithExt).collect(Collectors.toSet()));
		assertEquals(Set.of("Foo.eng.srt"),            SubtitleSidecarFiles.find(foo).stream().map(FSPath::getFilenameWithExt).collect(Collectors.toSet()));
	}

	@Test
	public void testMoveAlong() throws Exception {
		var root = createAutocleanedDir("subs_move");
		var srcDir = root.append("old");
		srcDir.mkdirsWithException();
		var dstDir = root.append("new", "sub");

		var oldVideo = touch(srcDir, "Old Name.mkv");
		touch(srcDir, "Old Name.eng.srt");
		touch(srcDir, "Old Name.de.forced.srt");
		touch(srcDir, "Unrelated.srt");

		var newVideo = dstDir.append("New Name [ENG].mkv");
		dstDir.mkdirsWithException();
		assertTrue(oldVideo.renameToSafe(newVideo));

		assertTrue(SubtitleSidecarFiles.moveAlong(oldVideo, newVideo));

		assertTrue(dstDir.append("New Name [ENG].eng.srt").fileExists());
		assertTrue(dstDir.append("New Name [ENG].de.forced.srt").fileExists());
		assertFalse(srcDir.append("Old Name.eng.srt").exists());
		assertFalse(srcDir.append("Old Name.de.forced.srt").exists());
		assertTrue(srcDir.append("Unrelated.srt").fileExists());
	}

	@Test
	public void testMoveAlongNeverOverwrites() throws Exception {
		var dir = createAutocleanedDir("subs_nooverwrite");

		var oldVideo = dir.append("A.mkv");
		touch(dir, "A.eng.srt");
		var existing = dir.append("B.eng.srt");
		existing.writeAsUTF8TextFile("keep");

		assertFalse(SubtitleSidecarFiles.moveAlong(oldVideo, dir.append("B.mkv")));
		assertEquals("keep", existing.readAsUTF8TextFile());
		assertTrue(dir.append("A.eng.srt").fileExists());
	}
}
