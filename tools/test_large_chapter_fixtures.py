"""Offline regression checks. Run python -m unittest discover -s tools."""
import io
import json
import tempfile
import unittest
from contextlib import redirect_stdout
from pathlib import Path
from statistics import mean, median
from unittest.mock import patch

if __package__:
    from . import generate_large_chapter_fixtures as fixtures
else:
    import generate_large_chapter_fixtures as fixtures


def sample(alias):
    profile, = fixtures.select_profiles(alias)
    output = io.BytesIO()
    entry = fixtures.render(profile, output)
    return entry, output.getvalue().decode(entry["encoding"])


class NovelTests(unittest.TestCase):
    def test_exact_length_and_complete_endings(self):
        for length in range(4, 512):
            lines = list(fixtures.novel_text.paragraphs(str(length), length))
            self.assertEqual(sum(map(len, lines)), length)
            for line in lines:
                self.assertIn(line[-1], "。！？”…")
                self.assertEqual(line.count("“"), line.count("”"))

    def test_prose_rhythm(self):
        entry, text = sample("500k")
        lines = [s.strip() for s in text.splitlines() if s.startswith("　　")]
        sizes = list(map(len, lines))
        self.assertEqual(sum(sizes), 500_000)
        self.assertEqual(len(lines), entry["chapter_stats"][0]["body_paragraphs"])
        self.assertAlmostEqual(mean(sizes), 53.75, delta=5)
        self.assertAlmostEqual(median(sizes), 50, delta=5)
        self.assertAlmostEqual(sorted(sizes)[len(lines) * 9 // 10], 92, delta=10)
        self.assertAlmostEqual(sum("“" in s for s in lines) / len(lines), .413, delta=.04)
        self.assertGreater(len(set(lines)) / len(lines), .94)

    def test_single_paragraph_and_no_toc(self):
        entry, text = sample("500k-single")
        title, body = text.split("\n\n")
        self.assertEqual(entry["chapter_titles"], [title])
        self.assertEqual(len(body), 500_000)
        self.assertNotIn("\n", body)
        entry, text = sample("no-toc")
        self.assertEqual(entry["expected_toc_chapters"], 0)
        self.assertEqual(len(text), 60_000)
        self.assertNotIn("\n", text)

    def test_chapter_isolation_and_markers(self):
        entry, text = sample("three")
        first, x, middle, y, last, z = text.split("\n\n")
        self.assertEqual(entry["chapter_titles"], [first, middle, last])
        self.assertEqual(len({s[:100] for s in (x, y, z)}), 3)
        self.assertEqual(len(entry["markers"]), 3)
        for pct, item in zip((25, 50, 75), entry["markers"]):
            token = f"【合成定位标记{pct}】"
            self.assertEqual(item["text"], token)
            self.assertEqual(item["chapter_index"], 1)
            self.assertEqual(text.count(token), 1)
            pos = text.index(token)
            self.assertEqual(pos, item["raw_char_offset"])
            self.assertEqual(len(text[:pos].encode("utf-16-le")) // 2, item["utf16_offset"])
            prefix = y[:y.index(token)]
            chars = sum(len(s.strip()) for s in prefix.splitlines() if s.startswith("　　"))
            self.assertTrue(0 <= chars - 500_000 * pct // 100 < 300)

    def test_utf16_offsets_differ_for_supplementary_characters(self):
        def paragraphs(seed, count):
            for _ in range(4):
                yield "𠮷" + "水" * (count // 4 - 1)

        with patch.object(fixtures.novel_text, "paragraphs", paragraphs):
            entry, text = sample("30k")
        self.assertEqual(entry["utf16_code_units"], len(text) + 4)
        for index, item in enumerate(entry["markers"], 1):
            self.assertEqual(item["utf16_offset"], item["raw_char_offset"] + index)


class ManifestTests(unittest.TestCase):
    def test_exact_selection(self):
        self.assertEqual([p["name"] for p in fixtures.select_profiles("500k,2m")],
                         ["single_chapter_500k_chars.txt", "single_chapter_2m_chars.txt"])
        with self.assertRaises(ValueError):
            fixtures.select_profiles("500k,missing")

    def test_replay_and_reject_invalid_manifests(self):
        with tempfile.TemporaryDirectory() as tmp, redirect_stdout(io.StringIO()):
            folder = Path(tmp)
            selected = fixtures.select_profiles("30k")
            fixtures.generate(folder, selected, force=True)
            path = folder / fixtures.MANIFEST_NAME
            original = path.read_bytes()
            fixtures.generate(folder, selected, force=False)
            self.assertEqual(path.read_bytes(), original)
            fixtures.verify(folder, selected)
            with self.assertRaises(ValueError):
                fixtures.verify(folder, fixtures.PROFILES)
            for field, value in (("markers", []), ("expected_toc_chapters", 999),
                                 ("target_body_text_chars", [1])):
                data = json.loads(original)
                data["profiles"][0][field] = value
                path.write_text(json.dumps(data), encoding="utf-8")
                with self.assertRaises(ValueError):
                    fixtures.verify(folder, selected)
            data = json.loads(original)
            data.update(profile_count=0, profiles=[])
            path.write_text(json.dumps(data), encoding="utf-8")
            with self.assertRaises(ValueError):
                fixtures.verify(folder, selected)
            path.write_bytes(original)
            (folder / selected[0]["name"]).write_bytes(b"stale")
            with self.assertRaises(ValueError):
                fixtures.verify(folder, selected)
            with self.assertRaises(ValueError):
                fixtures.generate(folder, fixtures.select_profiles("no-toc"), force=False)
