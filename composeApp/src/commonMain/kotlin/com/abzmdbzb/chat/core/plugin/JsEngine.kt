package com.abzmdbzb.chat.core.plugin

/**
 * 轻量脚本引擎抽象：Android 与桌面端都用 Rhino 解释执行插件 JS。
 * 内核只通过字符串/JSON 与脚本交互，避免平台类型泄漏到 commonMain。
 */
interface JsEngine {
    /** 在当前作用域执行脚本（同一实例保留全局变量）；bindings 会注入为全局对象。返回脚本最后表达式字符串。 */
    fun eval(code: String, bindings: Map<String, Any?> = emptyMap()): String?

    /** 调用当前作用域里的全局函数并返回其字符串结果（null 表示无返回值）。 */
    fun callString(functionName: String, args: List<String?>): String?

    fun close()
}

expect fun createJsEngine(): JsEngine

/**
 * 插件 JS 运行时预置 API（对应 dsh 的 ctx 风格，这里命名为 abz）。
 * 所有插件脚本都在拥有 __host 对象的全局作用域中执行，因此可以读写设置、文件、执行命令、发 HTTP 请求。
 */
const val PLUGIN_JS_PRELUDE: String = """
var __abzHandlers = {};
var __abzActionHandlers = {};

var abz = {
  version: "1.0",
  on: function (event, fn) {
    if (typeof fn !== "function") return;
    if (!__abzHandlers[event]) __abzHandlers[event] = [];
    __abzHandlers[event].push(fn);
  },
  action: function (id, label, fn) {
    if (typeof fn !== "function") return;
    __abzActionHandlers[String(id)] = fn;
    __host.registerAction(String(id), String(label || id));
  },
  log: function (msg) { __host.log(String(msg)); },
  notify: function (msg) { __host.notify(String(msg)); },
  app: {
    version: function () { return __host.appVersion(); },
    platform: function () { return __host.platform(); },
    isDesktop: function () { return __host.platform() !== "android"; },
    config: function () { return JSON.parse(__host.getAppConfig()); },
    setConfig: function (obj) { return __host.setAppConfig(JSON.stringify(obj || {})); },
    setting: function (key) { return JSON.parse(__host.getSetting(String(key))); },
    setSetting: function (key, value) { return __host.patchSetting(String(key), JSON.stringify(value)); },
    setTheme: function (mode) { return __host.setTheme(String(mode)); },
    openSettings: function (tab) { __host.openSettings(String(tab || "")); },
    openUrl: function (url) { return __host.openUrl(String(url)); },
    checkUpdate: function () { __host.checkUpdate(); },
    installUpdate: function () { __host.installUpdate(); },
    dataDir: function () { return __host.dataDir(); }
  },
  config: {
    get: function () { return JSON.parse(__host.getConfig()); },
    set: function (obj) { return __host.setConfig(JSON.stringify(obj || {})); }
  },
  storage: {
    get: function (key, fallback) {
      var raw = __host.storageGet(String(key));
      if (raw === null || raw === undefined) return fallback === undefined ? null : fallback;
      try { return JSON.parse(raw); } catch (e) { return raw; }
    },
    set: function (key, value) { __host.storageSet(String(key), JSON.stringify(value)); },
    remove: function (key) { __host.storageRemove(String(key)); }
  },
  http: {
    request: function (method, url, headers, body) {
      var hs = headers ? JSON.stringify(headers) : "{}";
      var b = (body === undefined || body === null) ? null : (typeof body === "string" ? body : JSON.stringify(body));
      return JSON.parse(__host.httpRequest(String(method || "GET"), String(url), hs, b));
    },
    get: function (url, headers) { return abz.http.request("GET", url, headers, null); },
    post: function (url, body, headers) {
      if (headers === undefined) headers = { "Content-Type": "application/json" };
      return abz.http.request("POST", url, headers, body);
    }
  },
  fs: {
    read: function (path) { return __host.readFile(String(path)); },
    write: function (path, content) { return __host.writeFile(String(path), String(content)); },
    list: function (path) { return JSON.parse(__host.listDir(String(path))); },
    remove: function (path) { return __host.deleteFile(String(path)); }
  },
  exec: function (command) {
    return __host.exec(String(command));
  }
};

function __abz_dispatch(event, payloadJson) {
  var payload = null;
  if (payloadJson) {
    try { payload = JSON.parse(payloadJson); } catch (e) { payload = null; }
  }
  var list = __abzHandlers[event] || [];
  for (var i = 0; i < list.length; i++) {
    try {
      var r = list[i](payload);
      if (r !== undefined && r !== null) payload = (typeof r === "string") ? JSON.parse(r) : r;
    } catch (e) {
      __host.log("hook " + event + " error: " + e);
    }
  }
  if (payload === null || payload === undefined) return "";
  return JSON.stringify(payload);
}

function __abz_action(id, payloadJson) {
  var fn = __abzActionHandlers[String(id)];
  if (!fn) return "";
  var payload = null;
  if (payloadJson) { try { payload = JSON.parse(payloadJson); } catch (e) { payload = null; } }
  var r = fn(payload);
  if (r === undefined || r === null) return "";
  return (typeof r === "string") ? r : JSON.stringify(r);
}
"""