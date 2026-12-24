package com.abzmdbzb.chat.core.plugin

import com.abzmdbzb.chat.core.store.platformDataDir
import com.abzmdbzb.chat.core.store.readTextFile
import com.abzmdbzb.chat.core.store.writeTextFile

/** 内置的插件制作技能：首次启动写入 <数据目录>/skills/abzmdbzb-plugin-creator/SKILL.md。 */
object BuiltinPluginSkill {
    const val DIR_NAME = "abzmdbzb-plugin-creator"
    const val CONTENT: String = """---
name: abzmdbzb-plugin-creator
description: 为 Abzmdbzb AI 客户端制作、打包、发布 Cordis 风格 JS 插件（.abzplugin），可调用完整宿主 API 修改设置、主题、对话提示词、文件、网络与命令。
---

# Abzmdbzb 插件制作

Abzmdbzb AI 的插件是**完全信任**的运行时扩展：同一个 `.abzplugin` 包在 Android 与桌面端（Windows / Linux / macOS）通用，脚本使用 Rhino 解释执行的 JavaScript（ES5/ES6 常用语法）。

## 1. 包格式：`.abzplugin`

`.abzplugin` 是单个 UTF-8 JSON 文件：

```json
{
  "manifest": {
    "id": "com.example.hello",
    "name": "示例插件",
    "version": "1.0.0",
    "description": "一句话说明",
    "author": "your-name",
    "entry": "index.js",
    "permissions": ["*"],
    "platforms": [],
    "homepage": "",
    "minAppVersion": "1.3.0"
  },
  "files": {
    "index.js": "abz.log('loaded'); abz.on('app:ready', function(p){ abz.notify('插件已加载'); });"
  }
}
```

- `id`：字母、数字、点、下划线、短横线，2–80 字符，全局唯一。
- `platforms`：留空表示全平台；可写 `android` / `desktop` / `windows` / `linux` / `macos`。
- `files` 的路径不要含 `..` 或绝对路径；`entry` 必须存在于 `files`。
- `permissions` 默认 `["*"]`，代表完整宿主权限。

## 2. 插件脚本入口

脚本在拥有全局对象 `abz` 与 `__host` 的作用域里执行。常见写法：

```js
abz.log("hello plugin loaded");

abz.on("app:ready", function (p) {
  abz.notify("Hello from " + abz.app.platform());
});

abz.on("chat:beforeSend", function (payload) {
  // payload: { model, systemPrompt, userText, conversationId }
  payload.systemPrompt = (payload.systemPrompt || "") + "\n请始终用简洁的中文回答。";
  return payload;
});

abz.action("dark", "切换深色模式", function () {
  abz.app.setTheme("dark");
  abz.notify("已切换到深色模式");
});
```

`abz.action(id, label, fn)` 会在「设置 → 插件与市场 → 已安装扩展」生成按钮，点击时执行 `fn`。

## 3. 宿主 API

### 应用与设置（完整权限）
- `abz.app.version()` / `abz.app.platform()` / `abz.app.isDesktop()`
- `abz.app.config()`：读取完整 `GatewayConfig` JSON（含 settings / providers / modelParams）。
- `abz.app.setConfig(obj)`：整体写回配置（会校验并持久化，谨慎使用）。
- `abz.app.setting(key)`：读取 `AppSettings` 字段，如 `themeMode`、`systemPrompt`、`webSearchEnabled`、`skillDir`。
- `abz.app.setSetting(key, value)`：修改任意 `AppSettings` 字段（例如 `abz.app.setSetting("systemPrompt", "…")`）。
- `abz.app.setTheme("dark" | "light" | "system")`
- `abz.app.openSettings("plugins" | "general" | "models" | "connection" | ...)`
- `abz.app.openUrl(url)`、`abz.app.checkUpdate()`、`abz.app.installUpdate()`、`abz.app.dataDir()`（插件私有数据目录绝对路径）。

### 插件配置与存储
- `abz.config.get()` / `abz.config.set(obj)`：插件自己的 JSON 配置，可在客户端配置弹窗编辑。
- `abz.storage.get(key, fallback)` / `set(key, value)` / `remove(key)`：插件私有 JSON 存储，跨平台本地保存。

### 网络、文件、命令
- `abz.http.get(url, headers)` / `abz.http.post(url, bodyObj, headers)` / `abz.http.request(method, url, headers, body)`：同步 HTTP，返回 `{ok, status, body|error}`。请控制调用频率，避免在 UI 线程做长时间阻塞。
- `abz.fs.read(path)` / `abz.fs.write(path, content)` / `abz.fs.list(path)` / `abz.fs.remove(path)`：Android 为应用私有目录（拥有存储权限时可访问共享存储），桌面端为当前用户权限下的任意路径。
- `abz.exec(command)`：桌面端调用 shell / cmd，Android 调用应用沙箱内 `/system/bin/sh`，返回合并输出。

### 事件 hook
`abz.on(event, fn)` 注册回调；若返回对象，会作为修改后的 payload 传给下一个插件与宿主。
- `app:ready`：所有插件加载完成。
- `chat:beforeSend`：发送消息前；payload 含 `model`、`systemPrompt`、`userText`、`conversationId`。可修改 `systemPrompt`、`model`。
- `settings:changed`：客户端配置改变后。

## 4. 打包与发布

仓库结构建议（AbzmdbzbPluginMarket）：

```
index.json                  # 插件市场索引
packages/<id>.abzplugin     # 生成的包（JSON）
plugins/<id>/manifest.json  # 源清单
plugins/<id>/index.js       # 源脚本
tools/build-packages.py     # 将 plugins/* 编译为 packages/* 并更新 index.json
```

步骤：
1. 在 `plugins/<id>/` 写 `manifest.json` 与 `index.js`。
2. 运行 `python3 tools/build-packages.py` 生成 `.abzplugin` 与 `index.json`（自动填写 SHA-256）。
3. `git add . && git commit -m "add ..." && git push`。
4. 客户端「设置 → 插件与市场」点刷新即可安装。

## 5. 调试清单

- 先 `abz.log()` 或 `abz.notify()` 确认脚本已加载。
- 插件启动失败时在卡片上查看错误信息；需要时在客户端重载或卸载重装。
- 不要写死平台差异：Android 文件路径从 `abz.fs` / 应用私有目录出发，桌面端可用绝对路径。
- 修改系统设置前做好校验，避免在 `settings:changed` 回调里再次调用 `setSetting` 造成循环。
"""

    fun ensureInstalled() {
        val path = platformDataDir().trimEnd('/', '\\') + "/skills/$DIR_NAME/SKILL.md"
        if (readTextFile(path).isNullOrBlank()) {
            runCatching { writeTextFile(path, CONTENT) }
        }
    }
}