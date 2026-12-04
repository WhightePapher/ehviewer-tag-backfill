# EHLocal 使用与维护文档

> 一个安卓 App：把 `/sdcard/EHViewer/download` 里下载好的本子按**标签、类型**检索出来，
> 还能长按一键打包成 `.cbz` 带走。
> 下载目录**只读**：不改名、不移动、不删除、不写入任何文件（导出只写 `Download/EHLocal/`
> 或你自己选的目录），也不碰绿e 的数据库。

---

## 1. 现在装的是哪个包

| 用途 | 文件 | 大小 |
|---|---|---|
| **日常用（推荐）** | `EHLocal-release.apk` | 约 1.2 MB |
| 排错用（可 `run-as` 读数据库） | `EHLocal-debug.apk` | 约 9 MB |

下载地址：`https://github.com/WhightePapher/ehviewer-tag-backfill/tree/artifacts`

两个包签名相同，可以直接互相覆盖安装，**数据不会丢**。

---

## 2. 首次使用（4 步）

1. **装包** → 打开 App
2. **授权**：首页会提示「需要读取下载目录」→ 点「去授权」→ 打开「所有文件访问」开关
   - 如果系统不给这个权限，可以用「目录授权 (SAF)」退而求其次
3. **扫描**：授权后自动扫，1713 本约 20 秒（之后走增量，基本是秒开）
4. **补标签**（二选一或都做）：
   - **离线导入（强烈推荐，零网络）**：设置 → 导入标签 → 「选择 eh.db / JSON」→ 选绿e 数据库或导入用 JSON
   - **联网抓取（增量）**：首页点「更新标签」，一次最多 200 本

---

## 3. 日常使用

| 想要 | 怎么做 |
|---|---|
| 按标签找 | 顶部搜索框输入 `big breasts`、`parody:touhou project`（带命名空间用冒号） |
| 按类型筛 | 类型栏点 `Doujinshi` / `Non-H` / `Manga` … |
| 按标签点选 | 标签栏点 `female` 之类的命名空间，再选具体标签 |
| 多个标签怎么算 | 筛选栏右侧 `全部匹配`（默认，交集）/ `任一匹配`（并集）；顶部显示 `命中 N / 共 M 本` |
| 看某一本 | 点卡片 → 直接进图片查看器 |
| 导出成 CBZ（给 Komga / Tachiyomi 用） | 长按卡片 → **「导出压缩包 (CBZ)」**（菜单第一项，点完直接开始，不再弹框） |
| 一次导出很多本 | 长按卡片 → **「多选导出」** → 点卡片勾选（蓝色描边 + `✓ 已选`）→ 顶栏「全选本页 / 导出 / 取消」；返回键退出选择模式 |
| 复制路径 / 复制 e 站链接 / 用别的看图器打开 | 长按卡片 → 菜单 |

### 3.1 导出 CBZ 的规则

| 项 | 行为 |
|---|---|
| 目标目录 | 默认 `/sdcard/Download/EHLocal/`（不存在自动创建）；设置里用 SAF 选过导出目录就优先写那里 |
| 文件名 | `<gid>-<标题>.cbz`。标题先清洗：`/ \ : * ? " < > \|` 与控制字符换 `_`、连续空白压成一个、去首尾空白和尾部 `.`；超过 **80 字**时**在边界处断开**（优先级：空格 → `]` → `)` → `】` → `-` → `_`，一个都没有才硬切），切完再抹掉尾部空白/分隔符/悬空开括号，所以不会出现 `... [Chi.cbz` 这种半截名；标题清空则用 `<gid>.cbz`。重复导出同一本 = 覆盖，结果里注明「已覆盖」 |
| 打包内容 | 只取图片（`jpg jpeg png webp gif bmp`，大小写不敏感），跳过 `.ehviewer` 等隐藏文件和子目录，按文件名排序 |
| 压缩方式 | 全部 **STORED（不压缩）**：图片本来就是压缩格式，再 deflate 只浪费 CPU |
| 内存 | `ZipOutputStream` 直接套在目标输出流上，64KB 一块 `copyTo`，不整张读进内存（196 页 / 100 MB 在 `-Xmx64m` 下跑通） |
| 元数据 | zip 第一个条目 `ComicInfo.xml`：`Title` / `Series`(title_jpn) / `Genre`(类型) / `Tags` / `PageCount` / `LanguageISO`(有 `language:chinese` 才写 `zh`) / `Notes` |
| 进度 / 取消 | 状态栏显示「正在导出 37/196 …」；导出中按返回键 = 取消，`.tmp` 删掉，不留半成品 |
| 绝不 | 不往 `/sdcard/EHViewer/download` 写一个字节（导出目录取成下载库会直接报错）；不移动、不改名、不删除源文件 |

### 3.2 多选批量导出

| 项 | 行为 |
|---|---|
| 进入 | 长按任一卡片 → 「多选导出」（长按的那本自动勾上）；顶栏变「已选 N 本」，右侧「全选本页 / 导出 / 取消」，返回键 = 退出选择模式 |
| 选择态 | 卡片主色描边 + 右上角 `✓ 已选`；选择模式下点卡片 = 勾选/取消勾选，搜索与筛选照常可用 |
| 目标 | 和单本导出同一个目录（`/sdcard/Download/EHLocal/` 或 SAF 选的目录），重名照旧覆盖 |
| 执行 | **串行**：一本导完再导下一本；进度行 `正在导出 3/12：书名… (45/196)`，旁边列「成功 x / 失败 y」 |
| 失败 | 单本失败（没有图片 / 写不进去 / 磁盘满）只记原因，**继续下一本**；结束时弹结果：`批量导出完成：成功 11 / 失败 1` + 每本 `- <gid>-<标题>：原因` |
| 取消 | 返回键或「取消」→ 当前这本中断并删掉 `.tmp`，已完成的保留，结果里说「批量导出已取消」 |
| 空间检查 | 开跑前按各目录图片大小求和预估；目标分区可用空间不够就弹「预计需要 X，可用 Y，仍要继续？」。SAF 目录拿不到可用空间，跳过检查 |
| 只读 | 与单本一致：源目录只读，只写目标目录 |

### 3.3 检索语义（全部匹配 / 任一匹配）

筛选栏右侧的两段式开关，默认 **全部匹配**；选择存 `SharedPreferences` 的 `tagMatchMode`，重启保持。
记选中的标签集合为 S（可跨命名空间）、搜索框关键词集合为 K：

| 模式 | 标签 S | 关键词 K | S 与 K 之间 |
|---|---|---|---|
| **全部匹配**（默认，交集） | 每个标签都要有 | 每个词都要命中 | AND |
| **任一匹配**（并集） | 有任意一个就命中 | 任意一个命中就算 | **仍然 AND** |

- 关键词带冒号（`female:big breasts`）→ 按 `namespace:name` **精确**匹配标签；不带冒号（`big breasts`）→ 标签名子串或标题子串。
- 切词用**当前库里出现过的完整标签名**做最长匹配，所以 `big breasts`、`parody:touhou project` 这种含空格的标签不会被拆成两个词（库里没有的词仍按空格切）。
- 顶栏在有筛选时显示 `命中 N / 共 M 本`，切模式/改筛选 N 跟着变。

---

### 标签匹配模式（交集 / 并集）

筛选栏右侧有 `全部匹配 / 任一匹配` 开关，默认 **全部匹配**，选择会记住。

| 模式 | 含义 | 例子 |
|---|---|---|
| **全部匹配**（默认） | 选中的每个标签都要有，跨命名空间也是 AND | 勾 `female:yuri` + `female:fingering` → 429 本 |
| **任一匹配** | 只要有其中任意一个标签就显示 | 同样两个标签 → 873 本 |

两个细节：

- **标签块和关键词块之间永远取交集**：既勾了标签、又打了关键词，两边都要满足（任一匹配只作用于「标签内部」和「关键词内部」）
- 输入框支持完整标签名，**不会再被空格拆开**：搜 `big breasts` 命中的就是带 `female:big breasts` 这个标签的本子（179 本），不会因为标题里有 "big" 就混进来
- 带命名空间的写法是精确匹配：`parody:touhou project`、`female:big breasts`
- 有筛选时顶部显示 `命中 N / 共 M 本`

## 3.4 筛选面板（折叠 / 展开）

搜索框下面只有一条 **52dp 扁筛选栏**，默认折叠，把屏幕让给封面网格：

```
[ 筛选 · 3 ▾ ]   Doujinshi · 3 个标签 · 全部匹配            命中 429 / 1714
```

- 左侧 `筛选 · N`：N = 生效条件数（每个类型 1、每个标签 1，切「任一匹配」再 +1）；没有筛选时只显示 `筛选 ▾`。
- 中间是**生效筛选摘要**：`Doujinshi · 3 个标签 · 全部匹配`，多个类型显示 `Doujinshi 等 2 类`；没筛选时显示 `未筛选`。摘要超宽单行省略，不会把命中数挤掉。
- 右侧 `命中 x / y`；「更新标签」在跑时，栏下多一条 2dp 细进度条（栏本身仍 ≤ 54dp）。
- 点这条栏（或点 `筛选`、面板底部 `收起`）展开/收起，带 `expandVertically` / `shrinkVertically` 动画。
- 展开状态存 `SharedPreferences` 的 `filterPanelExpanded`，默认 `false`，杀进程重开保持。

展开后的面板里是原来那套控件，一个都没少：更新标签（进度 / 熔断 / 冷却倒计时）、
类型筛选（全部类型 / Doujinshi / Non-H / …）、`全部匹配 / 任一匹配` 开关 + 说明、
命名空间条（点开是标签面板）、已选标签（每个 chip 带 `×` 单独移除，旁边 `清空`）。

「增量扫描完成：共 N 个目录…」不再常驻一行，改成一次性 snackbar。

---

## 3.5 导出压缩包（CBZ）

### 单本

长按卡片 → 菜单第一项 **「导出压缩包 (CBZ)」** → 直接开跑，不弹选择框。

输出：`/sdcard/Download/EHLocal/<gid>-<标题>.cbz`（如果之前在设置里用 SAF 选过目录，就写那里）

### 多本

长按任意一本 → **「多选导出」** → 进入选择模式：

- 顶部显示 `已选 N 本`，右侧 `全选本页 / 导出 / 取消`
- 点卡片勾选/取消，选中卡片有蓝边和「✓ 已选」角标
- 返回键退出选择模式
- 串行导，一本一本写；单本失败只记录原因、不中断整体
- 结束弹窗：`批量导出完成：成功 11 / 失败 1` + 失败书名与原因
- 开始前会算一次可用空间，不够会先提示

### 合并包里有什么

```
<gid>-<标题>.cbz
├── ComicInfo.xml     ← Komga / Tachiyomi / Mihon 认这个
├── 00000001.webp
├── 00000002.webp
└── …
```

- 图片用 **STORED（不压缩）**：图片本来已是压缩格式，再压又慢又没收益
- `ComicInfo.xml` 带 `Title` / `Series`（日文原名）/ `Genre`（类型）/ `Tags`（全部标签）/ `PageCount` / `LanguageISO`
- 只打包图片（`jpg/jpeg/png/webp/gif/bmp`），跳过 `.ehviewer` 等隐藏文件

### 文件名规则

非法字符 `/ \ : * ? " < > |` 和控制字符换成 `_`，连续空格压成一个；
标题超过 80 字符时按 **空格 → `]` → `)` → `】` → `-` → `_`** 的优先级找最后一个边界断开，
不会切出半截括号；空标题用 `<gid>` 兜底。

同名文件直接覆盖（导出可重复执行），目录里不会出现 `xxx (2).cbz`。

### 性能参考

| 场景 | 实测 |
|---|---|
| 24 页 / 6 MB | 不到 1 秒 |
| 196 页 / 121 MB | 约 1 秒（UFS 顺序写 + 不压缩） |
| 内存 | 导出前后 Dalvik 堆基本不变（流式写，不整张读入） |

---

## 4. 标签从哪来（优先级）

```
① 离线导入（eh.db / JSON）     ← 零请求，一次性，最省事
② gdata 增量抓取               ← 只抓「没有标签且有 token」的，一次最多 200 本
```

导入的记录会被标成 `tag_state = 3`，**永远不会被 ② 重复请求**。

### 为什么不能全自动

标签不在下载目录里，只在绿e 的数据库里；而绿e 的 `eh.db` 在 App 私有目录，没有 root 读不到
（`adb shell` 和 Shizuku 的 ADB 模式都只有 shell 权限，实测 `Permission denied`）。

能拿到它的两条路：

- **`adb backup`**（电脑上，一次性）：`adb backup -f ehlocal.ab -noapk com.xjs.ehviewer`，解包取 `db/eh.db`
- **App 内导出**：⚠️ 绿e 自带的「设置 → 高级 → 导出」**不含 `Gallery_Tags` 表**（`EhDB.exportDB()` 只 copy 了 8 张表），导出来的是空标签

所以要么用 `adb backup`，要么用 gdata 慢慢补。

---

## 5. 温和抓取的参数（防再次被封 IP）

| 参数 | 值 |
|---|---|
| 每批 | 25 个 gid（e-hentai API 上限） |
| 批间隔 | 2.0 秒 + 0~300ms 随机抖动 |
| 单次运行上限 | 200 本，跑完提示剩余数 |
| 熔断 | 连续 3 批失败，或响应里出现 `banned` → 立即停 |
| 冷却期 | 从限流页解析「ban expires in X」，写入 `cooldownUntil`；期内点按钮**不发任何请求** |
| 断点续传 | 只抓 `tag_state=0` 且 token 非空，已成功的不重发 |

> 全量 1713 本大约 69 个请求、2 分钟。**不要反复整库重跑**——那才是被封的原因（实测被封 8 小时）。
> 正常使用场景是「新下了几本，点一下」，对站点就是噪声级别。

---

## 6. 常见问题

**Q：点「更新标签」失败，提示「连接被拒（ConnectException，代理端口对不对？）」**
代理端口错了。安卓 Clash Meta / Clash for Android 默认 **7890**；Clash Verge / 部分电脑客户端是 **7897**。
设置 → HTTP 代理里填 `http://127.0.0.1:7890`（留空 = 直连）。

**Q：提示「响应不是合法 JSON」或「IP banned…」**
出口 IP 被 e-hentai 限流了。等冷却期过去（App 会显示还要等多久），或换个节点。
别连续点——越点封得越久。

**Q：导入后标签数没变？**
导入只会补**库里没有标签**的本子。已经抓过的不会被覆盖。

**Q：有 9 本没有 `.ehviewer` 的书怎么办？**
这些是手工拷进去的目录，没有 gid/token。导入 `eh.db` 时会用 `DOWNLOADS.TOKEN` 自动补齐
（实测 9 本全部补齐，无 token 归零）。如果没导入过，它们永远不会有标签。

**Q：App 会不会改我的下载目录？**
不会。只做 `listFiles` / `readText`。缩略图存在 App 私有目录（设置里能看到占用，可一键清空）。
验收时用 `find -newer` 对比过：除绿e 自己新下载的目录外，零改动。

---

## 7. 技术附录

### 7.1 `.ehviewer` 格式（SpiderInfo）

**头部是 `VERSION2`，没有等号**（EhViewer 原生实现是 `substring("VERSION".length())`）：

```
VERSION2        ← 第 1 行
00000017        ← 第 2 行 startPage（16 进制）
1000533         ← 第 3 行 gid
5bb16c3617      ← 第 4 行 token
1               ← 第 5 行 mode
2               ← 第 6 行 previewPages
20              ← 第 7 行 previewPerPage
24              ← 第 8 行 pages
0 500f950d69    ← 后续是逐页的哈希
```

v1 没有 VERSION 行：第 2 行 gid、第 3 行 token、第 6 行 pages。
目录名兜底：`^(\d{3,})-` 的前缀就是 gid。

### 7.2 绿e（SXJ, `com.xjs.ehviewer`）数据库表

```sql
Gallery_Tags(GID, ROWS, ARTIST, COSPLAYER, CHARACTER, FEMALE, "GROUP", LANGUAGE,
             MALE, MISC, MIXED, OTHER, PARODY, RECLASS, CREATE_TIME, UPDATE_TIME, LOCATION)
DOWNLOADS(GID, TOKEN, TITLE, TITLE_JPN, THUMB, CATEGORY, POSTED, UPLOADER, RATING,
          SIMPLE_LANGUAGE, STATE, LEGACY, TIME, LABEL, ARCHIVE_URI)
DOWNLOAD_DIRNAME(GID, DIRNAME)
```

- `Gallery_Tags` 每个命名空间一列，值是**逗号分隔**的标签，没有前缀
- 字符串 `"None"` 是字面值，要当空处理
- 只在**打开画廊详情页**时才写入（`GalleryDetailTagsSyncTask`）；列表批量同步那段代码是注释掉的

### 7.3 CATEGORY 位标志（`EhConfig`）

| 值 | 类型 | 值 | 类型 |
|---|---|---|---|
| `0x1` | Misc | `0x40` | Cosplay |
| `0x2` | Doujinshi | `0x80` | Asian Porn |
| `0x4` | Manga | `0x100` | Non-H |
| `0x8` | Artist CG | `0x200` | Western |
| `0x10` | Game CG | `0x400` | Unknown |
| `0x20` | Image Set | | |

单个 bit，不会组合。语言在 `DOWNLOADS.SIMPLE_LANGUAGE`，不在这列里。

### 7.4 导入用 JSON 格式

```json
{"version":1,"source":"ehviewer_sxj","galleries":[
  {"gid":100001,"token":"aaaaaaaaaa","title":"...","title_jpn":"...",
   "category":"Doujinshi","tags":["female:big breasts","parody:touhou project"]}
]}
```

---

## 8. 构建

沙箱/PC 上需要 `ANDROID_HOME` 指向 SDK：

```bash
export ANDROID_HOME=/data/android-sdk
export GRADLE_USER_HOME=/data/gradle-home
cd android && ./gradlew --no-daemon assembleRelease
```

产物：`android/app/build/outputs/apk/release/app-release.apk`

发布到 `artifacts` 分支（orphan 分支，force push）供下载。

---

## 9. 验收基线（2026-12-03 真机实测）

| 项 | 结果 |
|---|---|
| 库规模 | 1715 本（1713 + 期间新下 2 本） |
| 扫描 | 全量约 20 秒；冷启动走缓存秒开 |
| 标签覆盖 | **1155 / 1715（67.3%）** |
| 无 token | **0**（原 9 本由 `DOWNLOADS.TOKEN` 补齐） |
| 类型分布 | Doujinshi 936 / Non-H 617 / Manga 135 / Artist CG 16 / Image Set 5 / Misc 3 / Game CG 2 |
| 滚动性能（release） | 518 帧 3 帧超时 = **0.58%**，p50 8ms，p90 12ms |
| 只读 | `find -newer` 复核：仅下载目录自身 + 绿e 新下的 2 个目录 |
| CBZ 导出（JVM 端到端，非真机） | 196 页 / 100 MB：`unzip -t` 通过、抽 3 页 sha256 与源一致、全部 STORED、`-Xmx64m` 跑通、重复导出覆盖 |
| 绿e 回归 | 下载列表 527 条正常，封面/评分/状态齐全 |

> 批量导出、新的文件名规则、取消/空间检查目前只有 JVM 单测覆盖（`./gradlew test` 129 个全绿）；
> 真机验收项（长标题文件名、3 本含 196 页大书、中途取消不留 `.tmp`、内存 ≤ 60MB）待真机跑。

---

## 10. 变更记录

| commit | 内容 |
|---|---|
| `807471b` | 首个可用版本：Kotlin + Compose 单模块，扫描 + gdata 抓标签 + 检索 |
| `2d1b424` | 修 `.ehviewer` 头是 `VERSION2`（无等号）导致标签全空 |
| `258b351` | 性能：菜单外提到屏幕级、封面状态单例、派生字符串预计算（42% → 0.58% 掉帧） |
| `2083629` | 温和抓取：增量 + 熔断 + 冷却 + 断点续传，错误可读，增量扫描 |
| `890a28d` | 离线导入：从 `eh.db` / JSON 导入标签与类型，零网络 |
| `b6d93b7` | 一键导出 CBZ（流式写、STORED、带 ComicInfo.xml） |
| `d32a9d3` | 导出改进：文件名边界截断、多选批量导出（串行/可取消/空间检查） |
| `ac20384` | 一键导出 CBZ：长按打包整本，STORED 流式写、ComicInfo.xml、进度/取消/覆盖 |
| `d32a9d3` | 导出改进：文件名按边界截断（空格 → `]` → `)` → `】` → `-` → `_`，不再留半截括号）、多选批量导出（串行、单本失败继续、可取消、开跑前空间检查） |
| `22e7ea8` | 筛选区收成可折叠面板：折叠只留 52dp 扁栏（`筛选 · N` + 摘要 + 命中数），展开状态存 `filterPanelExpanded`；扫描完成改一次性 snackbar |
