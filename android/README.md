# EHLocal —— 只读检索 EhViewer 本地库的 Android App

和本仓库的 PC 端 `ehbackfill.py` 配套：PC 端负责给文件补 `ComicInfo.xml` / 离线索引页，
**EHLocal 负责在手机上按「类型 + 标签 + 关键词」快速找到某一本，点开看原图**。

它**只读** `/sdcard/EHViewer/download`：不写、不改名、不移动、不删除其中任何文件，
也不读写 EhViewer（绿e）自己的数据库。索引和缩略图全部落在 App 私有目录。

## 构建

要求：JDK 17+、Android SDK（compileSdk 35 / build-tools 35）。

```bash
cd android
export ANDROID_HOME=/path/to/android-sdk
export ANDROID_SDK_ROOT=$ANDROID_HOME
./gradlew testDebugUnitTest        # 76 个 JVM 单测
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
3. 点「更新标签」：**温和模式** —— 25 个一批、批间隔 2.0s + 0~300ms 抖动，
   单次最多 200 本，每批落库，中断后再点就是断点续跑。
   - 连续 3 批失败、或响应体里出现 `banned` → 立即熔断，不再发请求；
   - 被限流时从页面文本解析 `The ban expires in X hours Y minutes`，把冷却期写进
     SharedPreferences；冷却期内点「更新标签 / 重试失败」只弹提示，一个请求都不发；
   - 失败条目可以点「重试失败 n」手动重发；已成功（`tag_state=1`）的永不重发。
4. 没有 `.ehviewer` 的书拿不到 token：卡片左上角标「无 token」，设置页显示总数。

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
│   ├── Json.kt / HtmlText.kt  极简 JSON 解析、HTML 实体还原
├── data/    Android 层：SQLite 索引、扫描器（原始路径 + SAF）、缩略图、设置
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
检索（关键词 AND、类型多选、标签同命名空间 OR 与跨命名空间 AND、标签频次统计）。
