# EHLocal —— 只读检索 EhViewer 本地库的 Android App

和本仓库的 PC 端 `ehbackfill.py` 配套：PC 端负责给文件补 `ComicInfo.xml` / 离线索引页，
**EHLocal 负责在手机上按「类型 + 标签 + 关键词」快速找到某一本，点开看原图**。

它**只读** `/sdcard/EHViewer/download`：不写、不改名、不移动、不删除其中任何文件，
也不会自己去翻 EhViewer（绿e）的数据库目录 —— 只有你在「导入标签」里通过系统文件选择器
**亲手选中的**那个 `eh.db`（或导出 JSON）会被只读一次，全程不联网。

## 构建

要求：JDK 17+、Android SDK（compileSdk 35 / build-tools 35）。

```bash
cd android
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
./gradlew testDebugUnitTest        # 204 个 JVM 单测（debug+release 各一遍）
./gradlew assembleDebug            # app/build/outputs/apk/debug/app-debug.apk
./gradlew assembleRelease          # app/build/outputs/apk/release/app-release.apk
```

- `minSdk 26` / `targetSdk 34`，单模块，依赖只有 Compose + activity + lifecycle + documentfile。
- Release 默认用本机 debug keystore 自签名（能直接侧载）；要换签名就在 `app/build.gradle.kts`
  的 `signingConfigs` 里换自己的配置。
- 产物大小：release ≈ 1.2 MB，debug ≈ 8.9 MB（都 < 10 MB）。

安装：

```bash
adb install -r app-debug.apk
```

## 首次使用

1. 打开 App → 按提示点「去授权」，在系统设置里打开 **所有文件访问**（Android 11+）；
   不想给这个权限就点「目录授权 (SAF)」选同一个 `EHViewer/download` 文件夹。
2. 授权后自动开始扫描；冷启动先用数据库缓存**秒开列表**，后台只补扫新增目录和
   `mtime` 变化的目录（设置页保留「全量重新扫描」入口）。
3. **先导入标签（推荐，零网络）**：设置页 →「导入标签」→ 选绿e 导出的 `eh.db` 或导入用 JSON。
   - 按 `gid` 和本地库对齐，写入标签（`namespace:tag` 小写）、类型（SXJ 的 `DOWNLOADS.CATEGORY`
     是位标志，按 `EhConfig` 常量映射）、空着的标题 / 日文标题 / token；
   - 导入的行记 `tag_state=3`（imported），「更新标签」不会再请求它们；已有标题 / 分类不覆盖；
   - 结果形如 `导入完成：匹配 774 本 / 新增标签 774 / 补齐 token 9 / 跳过（库里没有）1271`，
     重复导入数字不变、标签不堆；
   - 只读你选的那个文件（SQLite 先复制到 App 私有缓存再只读打开，读完删掉），不发任何 HTTP 请求。
4. 点「更新标签」：**温和模式** —— 25 个一批、批间隔 2.0s + 0~300ms 抖动，
   单次最多 200 本，每批落库，中断后再点就是断点续跑。
   - 连续 3 批失败、或响应体里出现 `banned` → 立即熔断，不再发请求；
   - 被限流时从页面文本解析 `The ban expires in X hours Y minutes`，把冷却期写进
     SharedPreferences；冷却期内点「更新标签 / 重试失败」只弹提示，一个请求都不发；
   - 失败条目可以点「重试失败 n」手动重发；已成功（`tag_state=1`）的永不重发。
5. 没有 `.ehviewer` 的书拿不到 token：卡片左上角标「无 token」，设置页显示总数。
   这类书如果绿e 的 `DOWNLOADS.TOKEN` 里有 token，「导入标签」会一并补上，之后也能走 gdata。

## 权限说明

| 权限 | 用途 |
|---|---|
| `MANAGE_EXTERNAL_STORAGE` | 读取 `/sdcard/EHViewer/download`（Android 11+ 必须） |
| `READ_EXTERNAL_STORAGE`（maxSdk 32） | Android 8–12 的等价读取权限 |
| `INTERNET` | 只用于 `POST https://api.e-hentai.org/api.php` 拉标签 |

只读保证落在代码结构上：扫描路径里只有 `listFiles` / `readText` / `openInputStream`，
唯一的写操作是 App 私有目录下的缩略图缓存与 SQLite 索引。没有任何
`createNewFile` / `delete` / `renameTo` 调用下载目录。

## 代理说明

默认直连。Clash Meta / Clash for Android 的混合端口一般是 **7890**；
Clash Verge / 部分电脑客户端是 **7897**：

```
http://127.0.0.1:7890
```

代理只影响 `gdata` 请求。没有网络/代理时 App 仍可浏览、按标题搜索，
标签为空并提示「标签需要联网更新」。代理写错时错误会显示成
「连接被拒（ConnectException，代理端口对不对？）」，不会再是「响应不是合法 JSON」。

## 实现要点

```
android/app/src/main/java/com/whightepapher/ehlocal/
├── core/    纯 Kotlin，无 Android 依赖，可 JVM 单测
│   ├── SpiderInfo.kt      .ehviewer v1/v2 解析 + 目录名 gid 兜底
│   ├── FileLibraryScan.kt 目录扫描（只读，按 mtime 增量）
│   ├── Gdata.kt           gdata 协议 / 25 个一批 / 熔断 / 抖动 / HTTP 代理
│   ├── FetchErrors.kt     限流页解析（cooldownUntil）+ 可读错误文本
│   ├── LibraryQuery.kt    关键词 AND、类型多选、标签「同命名空间 OR / 跨命名空间 AND」
│   ├── Tags.kt            标签命名空间与存储编码
│   ├── SxjImport.kt       绿e(SXJ) eh.db / JSON 的标签拆分、category 位标志、导入合并计划
│   ├── LibrarySql.kt      galleries 建表 SQL + 扫描/导入要写的列（JVM 单测共用）
│   ├── CbzExport.kt       导出文件名（清洗 + 边界截断）、图片筛选排序、ZIP 条目重排、ComicInfo.xml
│   ├── ExportFormat.kt    导出格式（CBZ = 图片 + ComicInfo / ZIP = 只有图片，给 EH 导入）
│   ├── ExportPassword.kt  导出密码（恰好 4 位数字；只活在本次选择模式，不落盘）
│   ├── CbzWriter.kt       流式 STORED zip 写入 + CRC 预扫（64KB 缓冲）；可选密码时换 zip4j 流式 writer（ZipCrypto）
│   ├── BatchExport.kt     批量导出的结果汇总 / 空间检查 / 字节数格式化
│   ├── BatchRun.kt        串行批量调度（失败继续、取消只停当前这本）
│   ├── Json.kt / HtmlText.kt  极简 JSON 解析、HTML 实体还原
├── data/    Android 层：SQLite 索引、扫描器（原始路径 + SAF）、缩略图、设置、SxjImportSource（SAF 只读导入）
└── ui/      Compose：列表（两列网格）、筛选芯片、标签面板、设置页
```

- 索引库 `ehlocal.db`（App 私有）：`dirname / gid / token / pages / title / title_jpn /
  category / tags / tag_state / tag_error`。
- 缩略图在 `filesDir/thumbs/<sha1(dirname)>.jpg`，设置页可清空。
- 点条目 → `ACTION_VIEW` 打开该本第一张图；长按 → 复制目录路径 / 复制 e 站链接
  （`https://e-hentai.org/g/<gid>/<token>/`）/ 复制 gid / 用图片查看器打开。
- 单个目录解析失败只计入「跳过」，不会影响整体扫描。

## 已知限制

- **没有 token 的本子查不到标签**（只有目录名 `gid-标题` 兜底的那些）。
- 已删除 / 私密 / 刚上传未索引的本子会返回错误，显示为标签失败，可重试。
- gdata 限速：25 个/批、批间隔 2.0s + 0~300ms 抖动，单次最多 200 本；
  整库补标签请分多次点（每轮 < 200 本，日常增量只有新下的几本）。
- SAF 模式能用，但没有 `MANAGE_EXTERNAL_STORAGE` 时扫描明显更慢（每个目录一次 `DocumentFile` 查询）。
- 只支持 Android 8.0+；图片打开依赖系统里装有图片查看器。
- 应用界面为中文，深色主题。

## 测试

```bash
./gradlew testDebugUnitTest
```

覆盖：`.ehviewer` v1/v2/CRLF/异常行、目录名兜底、1713 目录全量扫描、
按 `mtime` 的增量扫描（新增 / 变化 / 未变 / v1 旧行补记 mtime）、
gdata 请求构造与响应解析（HTML 转义、`gid` 错误、顶层错误、非 JSON 响应带 HTTP 码）、
批大小 25 / 200 本上限 / 2.0s + 抖动 / 连续 3 批熔断 / `banned` 熔断与冷却解析 /
4xx 不重试 / 5xx 退避重试 / 断点续跑 / 取消、
检索（关键词 AND、类型多选、标签同命名空间 OR 与跨命名空间 AND、标签频次统计）、
绿e 离线导入（用 `app/src/test/resources/sxj_sample_eh.db` 真实 SQLite 文件 + 手写 JSON：
标签按命名空间拆分、`None` 当空、category 位标志 1/2/4/8/16/32/256/1024、
空标题/token 才补、已有值不覆盖、`tag_state=3`、重复导入数字与标签不变、重扫不抹掉导入的 token）、
CBZ 文件名（非法字符换 `_`、空白压缩、80 字边界截断含全角 `】`、无边界硬切、空标题兜底 gid、
重名覆盖 vs 编号）、批量导出（结果汇总文案、空间检查、串行顺序、失败继续、取消只停当前这本）、
纯图片 ZIP（乱序 + 混合扩展名重排成 8 位补零条目、只图片过滤、包内无 ComicInfo 且全 STORED）、
导出加密（密码只收恰好 4 位数字、`0000` 合法；无密码产出条目名/STORED 不变；有密码用 zip4j 读回校验 ZipCrypto、错密码必须失败）、
标签面板搜索（子串、忽略大小写、空查询恢复全部）。
