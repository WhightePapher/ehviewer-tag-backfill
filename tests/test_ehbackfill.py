#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""离线单元测试：不联网。"""
import json
import os
import sys
import tempfile
import unittest

sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
import ehbackfill as eb  # noqa: E402

EHV_V2 = """VERSION=2
0
1234567
a1b2c3d4e5
0
0
0
20
0 1111aaaa
1 2222bbbb
"""

EHV_V1 = """0
7654321
deadbeef01
0
0
12
0 1111aaaa
"""

META = {
    "gid": 1234567, "token": "a1b2c3d4e5", "title": "Some Doujin",
    "title_jpn": "サンプル", "category": "Doujinshi", "filecount": "20",
    "rating": "4.5", "posted": "1700000000", "uploader": "someone",
    "tags": ["female:big breasts", "language:chinese", "artist:some artist",
             "group:some group", "parody:original"],
}


class TestParse(unittest.TestCase):
    def test_v2(self):
        with tempfile.NamedTemporaryFile("w", suffix=".ehviewer", delete=False, encoding="ascii") as f:
            f.write(EHV_V2)
            p = f.name
        try:
            info = eb.parse_ehviewer(p)
            self.assertEqual(info["gid"], 1234567)
            self.assertEqual(info["token"], "a1b2c3d4e5")
            self.assertEqual(info["pages"], 20)
        finally:
            os.unlink(p)

    def test_v1(self):
        with tempfile.NamedTemporaryFile("w", suffix=".ehviewer", delete=False, encoding="ascii") as f:
            f.write(EHV_V1)
            p = f.name
        try:
            info = eb.parse_ehviewer(p)
            self.assertEqual(info["gid"], 7654321)
            self.assertEqual(info["pages"], 12)
        finally:
            os.unlink(p)

    def test_garbage(self):
        with tempfile.NamedTemporaryFile("w", delete=False, encoding="ascii") as f:
            f.write("not a spider info\n")
            p = f.name
        try:
            self.assertIsNone(eb.parse_ehviewer(p))
        finally:
            os.unlink(p)



    def test_real_file_without_equals_sign(self):
        """真实 .ehviewer 头部是 `VERSION2`（没有等号），必须能解析。"""
        import pathlib
        fx = pathlib.Path(__file__).parent / "fixtures" / "ehviewer_real_v2_1000533.txt"
        info = eb.parse_ehviewer(str(fx))
        self.assertIsNotNone(info)
        self.assertEqual(info["gid"], 1000533)
        self.assertEqual(info["token"], "5bb16c3617")
        self.assertEqual(info["pages"], 24)

    def test_real_file_second_sample(self):
        import pathlib
        fx = pathlib.Path(__file__).parent / "fixtures" / "ehviewer_real_v2_1038359.txt"
        info = eb.parse_ehviewer(str(fx))
        self.assertIsNotNone(info)
        self.assertEqual(info["gid"], 1038359)
        self.assertEqual(info["token"], "dbb1da7c70")


class TestScan(unittest.TestCase):
    def test_scan(self):
        with tempfile.TemporaryDirectory() as root:
            a = os.path.join(root, "1234567-Some Doujin")
            b = os.path.join(root, "7654321-Other")
            c = os.path.join(root, "junk")
            for d in (a, b, c):
                os.makedirs(d)
            open(os.path.join(a, ".ehviewer"), "w", encoding="ascii").write(EHV_V2)
            got = eb.scan_dir(root)
            self.assertEqual(len(got), 2)          # junk 目录没有 gid，跳过
            self.assertEqual(got[0]["gid"], 1234567)
            self.assertEqual(got[0]["source"], ".ehviewer")
            self.assertEqual(got[1]["gid"], 7654321)
            self.assertEqual(got[1]["source"], "dirname")


class TestWrite(unittest.TestCase):
    def test_comicinfo(self):
        rec = {"dirname": "1234567-Some Doujin", "gid": 1234567, "token": "a1b2c3d4e5", "pages": 20}
        xml = eb.comicinfo_xml(rec, META)
        self.assertIn("<Title>", xml)
        self.assertIn("female:big breasts", xml)
        self.assertIn("<LanguageISO>zh</LanguageISO>", xml)
        self.assertIn("https://e-hentai.org/g/1234567/a1b2c3d4e5/", xml)
        self.assertIn("<PageCount>20</PageCount>", xml)
        self.assertIn("<Writer>some artist, some group</Writer>", xml)

    def test_index(self):
        rec = {"dirname": "1234567-Some Doujin", "gid": 1234567, "token": "a1b2c3d4e5", "pages": 20}
        with tempfile.TemporaryDirectory() as d:
            out = os.path.join(d, "eh-index.html")
            eb.build_index([rec], {"1234567": META}, out)
            html = open(out, encoding="utf-8").read()
            self.assertIn("Some Doujin", html)
            self.assertIn("female", html)      # 命名空间统计
            self.assertIn('"rows"', html)


class TestFetch(unittest.TestCase):
    def test_cache_and_batch(self):
        class FakeResp:
            def __init__(self, payload): self.payload = payload
            def read(self): return self.payload
            def __enter__(self): return self
            def __exit__(self, *a): return False

        class FakeOpener:
            def __init__(self): self.calls = 0
            def open(self, req, timeout=0):
                self.calls += 1
                body = json.loads(req.data.decode())
                gid = body["gidlist"][0][0]
                return FakeResp(json.dumps({"gmetadata": [dict(META, gid=gid)]}).encode())

        opener = FakeOpener()
        orig = eb._opener
        eb._opener = lambda proxy: opener
        try:
            gallery = [{"gid": 1234567, "token": "a1b2c3d4e5"}]
            cache = eb.fetch_all(gallery, {}, None, batch=25, delay=0, verbose=False)
            self.assertEqual(len(cache), 1)
            self.assertEqual(cache["1234567"]["title"], "Some Doujin")
            # 再跑一次不该发请求
            calls = opener.calls
            eb.fetch_all(gallery, cache, None, batch=25, delay=0, verbose=False)
            self.assertEqual(opener.calls, calls)
        finally:
            eb._opener = orig


if __name__ == "__main__":
    unittest.main(verbosity=2)
