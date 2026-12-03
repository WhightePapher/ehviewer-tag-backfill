# ehviewer-tag-backfill

给 **EhViewer 的本地下载库**补回 E-Hentai 标签，并生成阅读器能识别的 `ComicInfo.xml` 和一个可筛选的离线索引页。

> EhViewer（白e / 彩e / 绿e）把标签存在 **App 自己的 SQLite 数据库**里，下载目录中只有图片和一个隐藏文件 `.ehviewer`（`gid` + `token` + 页数）。
> 所以一旦离开 App —— 换阅读器、重装、把库搬到 NAS —— 标签就全断了。
> 这个工具用 `.ehviewer` 里的 `gid`+`token` 回查 E-Hentai 官方 `gdata` 接口，把标签重新落到文件里。

只依赖 Python 3.9+ 标准库，不需要 root，不改动 App 数据库，不动图片。

## 安装

```bash
git clone https://github.com/WhightePapher/ehviewer-tag-backfill.git
cd ehviewer-tag-backfill
python3 ehbackfill.py --help
```

## 用法

一条龙：

```bash
python3 ehbackfill.py all \
  --dir "/sdcard/EHViewer/download" \
  --proxy http://127.0.0.1:7897        # 需要代理才能连 e-hentai
```

分步：

```bash
# 1. 扫目录：读出每本的 gid / token / 页数
python3 ehbackfill.py scan --dir "/sdcard/EHViewer/download" --out gallery.json

# 2. 查标签：25 个一批，默认 1.2s 间隔，结果实时写进 meta.json（可断点续跑）
python3 ehbackfill.py fetch --in gallery.json --out meta.json --proxy http://127.0.0.1:7897

# 3. 写文件：每本一个 ComicInfo.xml + 库根目录一个 eh-index.html
python3 ehbackfill.py write --dir "/sdcard/EHViewer/download" --gallery gallery.json --meta meta.json
```

`--dry-run` 只打印要写的路径，不落盘。

## 输出

```
EHViewer/download/
├── 1234567-某本子/
│   ├── 0001.jpg ...
│   └── ComicInfo.xml        ← 新增
├── 7654321-另一本/
│   ├── ...
│   └── ComicInfo.xml        ← 新增
└── eh-index.html            ← 新增
```

`ComicInfo.xml` 关键字段：

| 字段 | 内容 |
|---|---|
| `Title` | 原名 / 日文原名 |
| `Series` | 原名 |
| `Writer` | artist + group |
| `Genre` / `Tags` | 全部标签，保留命名空间（`female:big breasts`） |
| `LanguageISO` | 由 `language:` 标签映射（chinese→zh…） |
| `Web` | `https://e-hentai.org/g/<gid>/<token>/` |
| `PageCount` | 页数 |
| `Manga` | `YesAndRightToLeft` |

`eh-index.html` 是单文件离线页：按命名空间筛选、多关键词搜索（空格分隔、全部命中）、点标签直接搜。数据内嵌，不联网。

## 兼容性

- **Komga / Kavita**：扫描后按 `Genre`/`Tags`/`Writer`/`LanguageISO` 建筛选器
- **Mihon（Tachiyomi）本地源**：读取 `ComicInfo.xml` 的标题与标签
- **其它**：任何支持 ComicInfo.xml 的漫画库

## 三个版本的差异（供参考）

| | 白e（seven332） | 彩e（CN_SXJ） | 绿e（Overhauled） |
|---|---|---|---|
| 数据库 | greenDAO `eh.db` | greenDAO `eh.db` | Room `eh.db` |
| 标签存放 | ❌ 不存 | `Gallery_Tags` 表（按命名空间分列） | `GALLERIES.SIMPLE_TAGS` + `GALLERIES_FTS` 全文索引 |
| 下载页搜标签 | 只能搜标题 | 内存过滤，多标签用**两个空格**分隔，支持 `命名空间:标签` | FTS 全文检索 |
| 本工具 | ✅ | ✅ | ✅ |

三者都会在下载目录里写 `.ehviewer`，所以本工具对三个版本通用。

## 限制

- **必须有 token**：`gdata` 接口要 `gid`+`token` 成对。只有目录名（`gid-标题`）取不到 token 的本子会被跳过并列在 `scan` 的统计里。
- **可能查不到**：已删除 / 私密 / 刚上传还没索引的本子会返回错误，这类不会写 `ComicInfo.xml`。
- **限速**：接口一次最多 25 个，本工具默认 1.2s 间隔。1000 本约 40 分钟。
- **需要能连 e-hentai**：国内网络请用 `--proxy` 指向本地代理（Clash/v2ray 的 HTTP 端口）。

## 不做的事

- 不改 `eh.db`，不碰 App 内部数据
- 不移动、不改名、不重新下载图片
- 不抓取任何图片内容，只调公开的元数据接口

## 安卓客户端：EHLocal（`android/`）

手机上的**只读**检索器：扫 `/sdcard/EHViewer/download` 里每个子目录的 `.ehviewer`，
按 E-Hentai `gdata` 补标签，然后按「关键词 / 类型 / 标签」检索，点开直接看原图。

- 不写、不改名、不移动、不删除下载目录里的任何文件；不碰绿e 的数据库
- 索引和缩略图只存在 App 私有目录
- Kotlin + Jetpack Compose，minSdk 26 / targetSdk 34，release APK ≈ 1.2 MB

构建与权限说明见 [`android/README.md`](android/README.md)：

```bash
cd android
export ANDROID_HOME=/path/to/android-sdk
./gradlew testDebugUnitTest && ./gradlew assembleRelease
```

## License

MIT

---

## 安卓 App（EHLocal）

同一个仓库里的 `android/` 是一个只读的安卓检索客户端：直接读 `/sdcard/EHViewer/download`，
按标签/类型检索，支持从绿e 数据库离线导入标签。

**完整使用与维护文档见 [docs/EHLOCAL.md](docs/EHLOCAL.md)。**

APK 下载：https://github.com/WhightePapher/ehviewer-tag-backfill/tree/artifacts
