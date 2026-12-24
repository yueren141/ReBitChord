package com.music.bitchord.data.sources.module

import android.util.Base64
import com.dokar.quickjs.QuickJs
import com.dokar.quickjs.binding.FunctionBinding
import com.dokar.quickjs.binding.define
import com.music.bitchord.data.TrackLog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.PublicKey
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * [REBITCHORD-PATCH] LX（洛雪）自定义音源脚本的运行时：把一个洛雪脚本
 * 包装成 Spine 模块（`searchTracks` / `getTrackStreamUrl` 两个导出），跑在
 * 与模块索引同一套 [QuickJsExecutor] 沙箱池里。
 *
 * 洛雪脚本没有「搜索」——规范里只有 `lx.on("request")` 的 musicUrl 解析。
 *Spine 接口需要搜索返回候选曲目，所以适配层自带内置平台搜索（网易 wy、
 * 酷狗 kg 两个匿名可用接口），搜到曲目后把平台的 musicInfo 编进 trackId，
 * stream 请求来时解码出 musicInfo 交给脚本的 musicUrl 处理器换 URL。
 * trackId 自包含（base64url 的 musicInfo），不依赖引擎间的共享状态——
 * 池里每个引擎是独立 VM，共享 Map 会让一次 search 和一次 stream 撞上
 * 不同引擎时查不到曲目。
 *
 * 协议与 LX Music 2.0 移动端一致：`lx.send("inited", {sources})` 声明
 * 平台/音质、`lx.on("request", handler)`、`handler({source, action, info})`
 * 返回 URL 字符串。`lx.utils.crypto` 走 Kotlin 桥 [bindLxCrypto]（洛雪
 * 脚本的 URL 解析大量依赖 AES/MD5/RSA）。
 */
internal object LxScriptRuntime {

    private const val TAG = "BitChord"

    /** 全部 LX 脚本共用一个 namespace，moduleId 用脚本 id 区分。 */
    private const val NAMESPACE = "lx-scripts"

    /**
     * Spine 请求的音质档位到洛雪脚本认识的值。洛雪脚本按 `info.type` 选
     * 接口参数（128k/320k/flac），模块协议传 LOSSLESS/HIGH/LOW。
     */
    private fun lxQualityFor(spineQuality: String): String = when {
        spineQuality.equals("LOSSLESS", ignoreCase = true) -> "flac"
        spineQuality.equals("HIGH", ignoreCase = true) -> "320k"
        else -> "128k"
    }

    // ── Engine lifecycle ──────────────────────────────────────────────────

    suspend fun load(scriptId: String, header: com.music.bitchord.data.LxScriptStore.Header, scriptCode: String): Result<Unit> {
        val info = org.json.JSONObject()
            .put("name", header.name)
            .put("description", header.description)
            .put("version", header.version)
            .put("author", header.author)
            .put("homepage", "")
            .put("rawScript", scriptCode)
        // 顺序就是协议：适配层（含惰性 lx getter）→ 脚本本体（顶层 lx.on /
        // lx.send 触发 getter 装上 lx）→ 导出注册。lx 必须在脚本求值前可解
        // 析——getter 在 PREFIX 里就已挂好，install 惰性到首次访问。
        val wrapped = LX_MODULE_PREFIX +
            "\n__lx.setScriptInfo(" + org.json.JSONObject.quote(info.toString()) + ");\n" +
            ";(function(){\n" + scriptCode + "\n})();\n" +
            LX_MODULE_SUFFIX
        return QuickJsExecutor.loadModule(
            namespace = NAMESPACE,
            moduleId = scriptId,
            jsCode = wrapped,
            fetchBase = "",
            extraSetup = ::bindLxCrypto,
        )
    }

    fun unload(scriptId: String) {
        QuickJsExecutor.unload(NAMESPACE, scriptId)
    }

    suspend fun searchTracks(scriptId: String, query: String, limit: Int): Result<String> =
        QuickJsExecutor.callExport(
            namespace = NAMESPACE,
            moduleId = scriptId,
            functionName = "searchTracks",
            args = listOf(JsLiteral.encode(query), limit.toString(), JsLiteral.encode("{}")),
        )

    suspend fun getStreamUrl(scriptId: String, trackId: String, spineQuality: String): Result<String> =
        QuickJsExecutor.callExport(
            namespace = NAMESPACE,
            moduleId = scriptId,
            functionName = "getTrackStreamUrl",
            args = listOf(
                JsLiteral.encode(trackId),
                JsLiteral.encode(lxQualityFor(spineQuality)),
                JsLiteral.encode("{}"),
            ),
        )

    // ── Crypto bridge ─────────────────────────────────────────────────────

    /**
     * 洛雪 `lx.utils.crypto` 的宿主实现。签名与返回形状照搬 LX Music 的
     * node 宿主：AES/RSA 进出都是 base64 文本，MD5 返回 hex。算法名是
     * OpenSSL 风格（`aes-128-cbc`、`aes-256-ecb`……），按 key 字节长和
     * 模式段组装转换式；padding 统一 PKCS5——洛雪脚本无一例外依赖它。
     */
    private suspend fun bindLxCrypto(qjs: QuickJs) {
        qjs.define("__lx_host") {
            function("md5", object : FunctionBinding<String> {
                override fun invoke(args: Array<Any?>): String {
                    val digest = MessageDigest.getInstance("MD5")
                        .digest((args[0]?.toString() ?: "").toByteArray(Charsets.UTF_8))
                    return digest.joinToString("") { "%02x".format(it) }
                }
            })
            function("aesEncrypt", object : FunctionBinding<String> {
                override fun invoke(args: Array<Any?>): String = runCipher(
                    mode = args[3]?.toString() ?: "aes-128-cbc",
                    keyB64 = args[1]?.toString().orEmpty(),
                    ivB64 = args[2]?.toString().orEmpty(),
                    dataB64 = args[0]?.toString().orEmpty(),
                    encrypt = true,
                )
            })
            function("aesDecrypt", object : FunctionBinding<String> {
                override fun invoke(args: Array<Any?>): String = runCipher(
                    mode = args[3]?.toString() ?: "aes-128-cbc",
                    keyB64 = args[1]?.toString().orEmpty(),
                    ivB64 = args[2]?.toString().orEmpty(),
                    dataB64 = args[0]?.toString().orEmpty(),
                    encrypt = false,
                )
            })
            function("rsaEncrypt", object : FunctionBinding<String> {
                override fun invoke(args: Array<Any?>): String {
                    val data = b64decode(args[0]?.toString().orEmpty())
                    val pem = args[1]?.toString().orEmpty()
                        .replace("-----BEGIN PUBLIC KEY-----", "")
                        .replace("-----END PUBLIC KEY-----", "")
                        .replace("\\s".toRegex(), "")
                    val spec = X509EncodedKeySpec(b64decode(pem))
                    val pub: PublicKey = KeyFactory.getInstance("RSA").generatePublic(spec)
                    val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
                    cipher.init(Cipher.ENCRYPT_MODE, pub)
                    return Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP)
                }
            })
        }
    }

    private fun runCipher(mode: String, keyB64: String, ivB64: String, dataB64: String, encrypt: Boolean): String {
        val key = b64decode(keyB64)
        val data = b64decode(dataB64)
        val bits = key.size * 8
        val transformation = when {
            mode.endsWith("cbc", ignoreCase = true) -> "AES/CBC/PKCS5Padding"
            mode.endsWith("ecb", ignoreCase = true) -> "AES/ECB/PKCS5Padding"
            else -> "AES/CBC/PKCS5Padding"
        }
        val cipher = Cipher.getInstance(transformation)
        val keySpec = SecretKeySpec(key.copyOf(bits / 8), "AES")
        if (transformation.contains("CBC")) {
            val iv = if (ivB64.isEmpty()) ByteArray(16) else b64decode(ivB64)
            cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, keySpec, IvParameterSpec(iv))
        } else {
            cipher.init(if (encrypt) Cipher.ENCRYPT_MODE else Cipher.DECRYPT_MODE, keySpec)
        }
        return Base64.encodeToString(cipher.doFinal(data), Base64.NO_WRAP)
    }

    private fun b64decode(text: String): ByteArray = Base64.decode(text, Base64.NO_WRAP)

    // ── The LX adapter script ─────────────────────────────────────────────

    /**
     * 适配层的 JS 前半：QuickJS polyfill、lx API、内置平台搜索。脚本本体
     * 由 [LX_MODULE_SUFFIX] 前的调用点插入 IIFE 中执行，后半个收尾注册
     * CommonJS 导出。
     *
     * trackId 形如 `b64:<base64url(JSON)>`，内嵌 `{source, musicInfo}`——
     * search 与 stream 之间零共享状态，见类注释。
     */
    private const val LX_MODULE_PREFIX = """
/*
 * LX source adapter (ReBitChord). Runs one LX music-source script inside
 * QuickJS: polyfills the web APIs the LX API expects, exposes the lx object
 * per the LX Music 2.0 mobile spec, provides built-in anonymous search for
 * the wy/kg platforms (LX scripts only resolve URLs — search is the host's
 * job), and re-exports the pair of functions the Spine module protocol calls.
 */
'use strict';
var __lx = (function() {
  // ── Web API polyfills QuickJS lacks ──
  var utf8Encode = function(text) {
    var s = String(text), out = [], i = 0;
    while (i < s.length) {
      var c = s.codePointAt(i);
      if (c < 0x80) out.push(c);
      else if (c < 0x800) out.push(0xC0 | (c >> 6), 0x80 | (c & 63));
      else if (c < 0x10000) out.push(0xE0 | (c >> 12), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
      else out.push(0xF0 | (c >> 18), 0x80 | ((c >> 12) & 63), 0x80 | ((c >> 6) & 63), 0x80 | (c & 63));
      i += c > 0xFFFF ? 2 : 1;
    }
    return out;
  };
  var utf8Decode = function(bytes) {
    var out = '', i = 0, b = bytes;
    while (i < b.length) {
      var c = b[i++];
      if (c < 0x80) out += String.fromCharCode(c);
      else if (c < 0xE0) out += String.fromCharCode(((c & 31) << 6) | (b[i++] & 63));
      else if (c < 0xF0) {
        out += String.fromCharCode(((c & 15) << 12) | ((b[i++] & 63) << 6) | (b[i++] & 63));
      } else {
        var cp = ((c & 7) << 18) | ((b[i++] & 63) << 12) | ((b[i++] & 63) << 6) | (b[i++] & 63);
        cp -= 0x10000;
        out += String.fromCharCode(0xD800 + (cp >> 10), 0xDC00 + (cp & 1023));
      }
    }
    return out;
  };
  var b64Alphabet = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';
  var b64encodeBytes = function(bytes) {
    var out = '', i;
    for (i = 0; i + 2 < bytes.length; i += 3) {
      out += b64Alphabet[bytes[i] >> 2] + b64Alphabet[((bytes[i] & 3) << 4) | (bytes[i+1] >> 4)]
           + b64Alphabet[((bytes[i+1] & 15) << 2) | (bytes[i+2] >> 6)] + b64Alphabet[bytes[i+2] & 63];
    }
    if (i + 1 === bytes.length) {
      out += b64Alphabet[bytes[i] >> 2] + b64Alphabet[(bytes[i] & 3) << 4] + '==';
    } else if (i + 2 === bytes.length) {
      out += b64Alphabet[bytes[i] >> 2] + b64Alphabet[((bytes[i] & 3) << 4) | (bytes[i+1] >> 4)]
           + b64Alphabet[(bytes[i+1] & 15) << 2] + '=';
    }
    return out;
  };
  var b64decodeToBytes = function(text) {
    var clean = String(text).replace(/[^A-Za-z0-9+/_-]/g, '').replace(/-/g, '+').replace(/_/g, '/');
    while (clean.length % 4) clean += '=';
    var out = [], buf = 0, bits = 0;
    for (var i = 0; i < clean.length; i++) {
      var v = b64Alphabet.indexOf(clean[i]);
      if (v < 0 || v > 63) continue;
      buf = (buf << 6) | v; bits += 6;
      if (bits >= 8) { bits -= 8; out.push((buf >> bits) & 0xFF); }
    }
    return out;
  };
  var b64url = function(text) {
    return b64encodeBytes(utf8Encode(text)).replace(/\+/g, '-').replace(/\//g, '_').replace(/=+$/, '');
  };
  var b64urlDecode = function(text) {
    return utf8Decode(b64decodeToBytes(text));
  };

  // ── The lx object, per the LX Music 2.0 mobile spec ──
  var EVENT_NAMES = { request: 'request', inited: 'inited', updateAlert: 'updateAlert' };
  var PLATFORMS = ['kw', 'kg', 'tx', 'wy', 'mg'];
  // Platforms the adapter can search for. LX scripts only resolve URLs; these
  // two anonymous endpoints are the search the built-in adapter supplies.
  var SEARCHABLE = { wy: true, kg: true };
  var requestHandler = null, isInited = false;
  var scriptSources = {};
  var scriptInfo = {};

  var setScriptInfo = function(info) {
    try { scriptInfo = JSON.parse(info); } catch (e) { scriptInfo = {}; }
  };

  var handleInited = function(info) {
    var declared = (info && info.sources) || {};
    for (var p in declared) {
      var s = declared[p];
      if (!s || s.type !== 'music') continue;
      scriptSources[p] = {
        name: typeof s.name === 'string' ? s.name : '',
        actions: Array.isArray(s.actions) ? s.actions : [],
        qualitys: Array.isArray(s.qualitys) ? s.qualitys : [],
      };
    }
  };

  // ── Built-in platform search ──
  var httpJson = async function(url, options) {
    var resp = await fetch(url, options || {});
    if (!resp.ok) throw new Error('HTTP ' + resp.status + ' from ' + url);
    return resp.json();
  };

  var searchWy = async function(query, limit) {
    var body = 's=' + encodeURIComponent(query) + '&type=1&offset=0&limit=' + limit;
    var data = await httpJson('https://music.163.com/api/search/get/web', {
      method: 'POST',
      headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
      body: body,
    });
    var songs = (data && data.result && data.result.songs) || [];
    return songs.map(function(song) {
      var artists = (song.artists || []).map(function(a) { return a.name; }).join(', ');
      return {
        source: 'wy',
        musicInfo: {
          songmid: String(song.id),
          name: song.name,
          singer: artists,
          album: song.album && song.album.name || '',
          interval: song.duration ? Math.round(song.duration / 1000) : 0,
        },
        title: song.name,
        artist: artists,
        album: song.album && song.album.name || '',
        duration: song.duration ? Math.round(song.duration / 1000) : 0,
      };
    });
  };

  var searchKg = async function(query, limit) {
    var data = await httpJson(
      'https://mobilecdn.kugou.com/api/v3/search/song?keyword=' + encodeURIComponent(query)
        + '&page=1&pagesize=' + limit,
    );
    var info = (data && data.data && data.data.info) || [];
    return info.map(function(row) {
      // kg rows name the track as "artist - title"; split on the first dash
      // and trust the artist field when the split looks wrong.
      var name = row.filename || '';
      var dash = name.indexOf(' - ');
      var title = dash > 0 ? name.substring(dash + 3) : name;
      var artist = dash > 0 ? name.substring(0, dash) : (row.singername || '');
      return {
        source: 'kg',
        musicInfo: {
          hash: row.hash,
          songId: String(row.songid),
          albumId: String(row.album_id || ''),
          name: title,
          singer: artist,
          interval: row.duration || 0,
        },
        title: title,
        artist: artist,
        album: row.albumname || '',
        duration: row.duration || 0,
      };
    });
  };

  var searchPlatform = async function(platform, query, limit) {
    try {
      if (platform === 'wy') return await searchWy(query, limit);
      if (platform === 'kg') return await searchKg(query, limit);
    } catch (e) {
      console.warn('LX search failed on ' + platform + ': ' + (e && e.message || e));
    }
    return [];
  };

  var searchAllPlatforms = async function(query, limit) {
    var platforms = Object.keys(scriptSources).filter(function(p) { return SEARCHABLE[p]; });
    if (!platforms.length) return [];
    var perPlatform = await Promise.all(platforms.map(function(p) {
      return searchPlatform(p, query, limit);
    }));
    // First of each before second of any: the best hit every platform holds
    // beats a platform's tail rows. Same interleaving the module host does.
    var merged = [], rank = 0;
    while (perPlatform.some(function(list) { return list.length > rank; })) {
      for (var i = 0; i < perPlatform.length; i++) {
        if (perPlatform[i][rank]) merged.push(perPlatform[i][rank]);
      }
      rank++;
    }
    return merged;
  };

  var trackIdFor = function(row) {
    return 'b64:' + b64url(JSON.stringify({ source: row.source, musicInfo: row.musicInfo }));
  };

  var decodeTrackId = function(trackId) {
    if (typeof trackId !== 'string' || trackId.indexOf('b64:') !== 0) {
      throw new Error('Invalid LX track id');
    }
    var decoded = JSON.parse(b64urlDecode(trackId.substring(4)));
    if (!decoded || !decoded.source || !decoded.musicInfo) {
      throw new Error('Invalid LX track payload');
    }
    return decoded;
  };

  // ── Spine exports ──
  var exports_ = {};
  exports_.searchTracks = async function(query, limit, context) {
    if (!isInited) throw new Error('LX script did not finish init');
    var rows = await searchAllPlatforms(String(query || ''), Math.min(limit || 10, 20));
    return {
      total: rows.length,
      tracks: rows.map(function(row) {
        return {
          id: trackIdFor(row),
          title: row.title,
          artist: row.artist,
          album: row.album,
          duration: row.duration,
          audioQuality: scriptSources[row.source]
            && scriptSources[row.source].qualitys.indexOf('flac') >= 0 ? 'LOSSLESS' : 'HIGH',
        };
      }),
    };
  };
  exports_.getTrackStreamUrl = async function(trackId, quality, context) {
    if (!requestHandler) throw new Error('LX script did not register a request handler');
    var payload = decodeTrackId(trackId);
    var answer = await requestHandler({
      source: payload.source,
      action: 'musicUrl',
      info: { type: quality, musicInfo: payload.musicInfo },
    });
    var url = typeof answer === 'string' ? answer
      : (answer && (answer.url || (answer.data && answer.data.url) || answer.playUrl || answer.music_url)) || '';
    url = String(url).trim();
    if (!url || url.length > 4096 || !/^https?:/i.test(url)) {
      throw new Error('LX script returned an invalid music URL');
    }
    return { streamUrl: url };
  };
  // The script body runs between PREFIX and SUFFIX; its top level calls
  // lx.on()/lx.send() immediately, so the lx binding exists here — lazily:
  // first access installs it (and replaces this accessor with the value).
  // configurable stays true for that replacement to be legal.
  Object.defineProperty(globalThis, 'lx', {
    configurable: true,
    get: function() { return __lx.install(); },
  });
  return {
    exports: exports_,
    scriptSources: function() { return scriptSources; },
    setScriptInfo: setScriptInfo,
    install: function() {
      var toBytes = function(d) {
        if (typeof d === 'string') return utf8Encode(d);
        if (Array.isArray(d) || ArrayBuffer.isView(d)) return Array.prototype.slice.call(d);
        if (d instanceof ArrayBuffer) return new Uint8Array(d);
        throw new Error('Unsupported data type');
      };
      var utils = {
        crypto: {
          md5: function(text) { return __lx_host.md5(String(text)); },
          randomBytes: function(size) {
            var b = new Uint8Array(size);
            for (var i = 0; i < size; i++) b[i] = Math.floor(Math.random() * 256);
            return b;
          },
          aesEncrypt: function(buf, mode, key, iv) {
            var data = __lx_host.aesEncrypt(b64encodeBytes(toBytes(buf)), b64encodeBytes(toBytes(key)),
              iv == null ? '' : b64encodeBytes(toBytes(iv)), String(mode));
            return b64decodeToBytes(data);
          },
          aesDecrypt: function(buf, mode, key, iv) {
            var data = __lx_host.aesDecrypt(b64encodeBytes(toBytes(buf)), b64encodeBytes(toBytes(key)),
              iv == null ? '' : b64encodeBytes(toBytes(iv)), String(mode));
            return b64decodeToBytes(data);
          },
          rsaEncrypt: function(buf, pub) {
            var data = __lx_host.rsaEncrypt(b64encodeBytes(toBytes(buf)), String(pub));
            return b64decodeToBytes(data);
          },
        },
        buffer: {
          from: function(input, enc) {
            if (typeof input === 'string') {
              if (enc === 'base64') return b64decodeToBytes(input);
              if (enc === 'hex') return new Uint8Array((input.match(/.{1,2}/g) || []).map(function(x) { return parseInt(x, 16); }));
              if (enc === 'binary' || enc === 'latin1') return new Uint8Array(Array.prototype.map.call(input, function(c) { return c.charCodeAt(0) & 0xFF; }));
              return new Uint8Array(utf8Encode(input));
            }
            if (Array.isArray(input) || ArrayBuffer.isView(input)) return new Uint8Array(input);
            if (input instanceof ArrayBuffer) return new Uint8Array(input);
            throw new Error('Unsupported buffer input');
          },
          bufToString: function(buf, fmt) {
            var b = toBytes(buf);
            if (fmt === 'hex') return Array.prototype.map.call(b, function(x) { return x.toString(16).padStart(2, '0'); }).join('');
            if (fmt === 'base64') return b64encodeBytes(b);
            if (fmt === 'binary' || fmt === 'latin1') return Array.prototype.map.call(b, function(x) { return String.fromCharCode(x); }).join('');
            return utf8Decode(b);
          },
        },
      };
      var lx = {
        EVENT_NAMES: EVENT_NAMES,
        version: '2.0.0',
        env: 'mobile',
        currentScriptInfo: scriptInfo,
        utils: utils,
        send: function(eventName, data) {
          return new Promise(function(resolve, reject) {
            if (eventName === EVENT_NAMES.inited) {
              if (isInited) return reject(new Error('Script is inited'));
              isInited = true;
              handleInited(data);
              return resolve();
            }
            if (eventName === EVENT_NAMES.updateAlert) return resolve();
            reject(new Error('Unsupported event: ' + eventName));
          });
        },
        on: function(eventName, handler) {
          if (eventName !== EVENT_NAMES.request) return Promise.reject(new Error('Unsupported event'));
          requestHandler = handler;
          return Promise.resolve();
        },
      };
      Object.defineProperty(globalThis, 'lx', { value: lx, writable: false, configurable: true, enumerable: true });
      return lx;
    },
  };
})();
"""

    /**
     * 适配层 JS 后半：脚本本体已执行完毕（其顶层 lx.on/lx.send 已生效），
     * 这里把 Spine 协议的导出挂到 CommonJS 接口上——QuickJsExecutor 的
     * `callExport` 只认 `module.exports.searchTracks / getTrackStreamUrl`。
     */
    private const val LX_MODULE_SUFFIX = """
;(function() {
  var mod = __lx.exports;
  if (typeof module !== 'undefined' && module.exports) {
    module.exports.searchTracks = mod.searchTracks;
    module.exports.getTrackStreamUrl = mod.getTrackStreamUrl;
  }
})();
"""

    /** 源屏幕的「能力」描述：脚本声明了哪些平台、内置搜索接得上几个。 */
    fun declaredPlatforms(scriptCode: String): List<String> {
        val hits = Regex("""['"](?:kw|kg|tx|wy|mg)['"]""").findAll(scriptCode).map { it.value.trim('\'', '"') }.toSet()
        return listOf("kw", "kg", "tx", "wy", "mg").filter { it in hits }
    }
}
