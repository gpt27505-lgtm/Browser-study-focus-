package com.focuslock.browser

import android.content.Context
import android.webkit.WebSettings
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.security.SecureRandom
import java.util.Locale

/**
 * Hardened Privacy & Anti-Fingerprinting Engine for Android WebView.
 *
 * 1. Dynamically reads the installed Android System WebView major version so User-Agent,
 *    HTTP Client Hints (Sec-CH-UA), JS userAgentData, and the real Chromium TLS/engine
 *    never contradict each other.
 * 2. Matches HTTP Accept-Language with navigator.language to prevent header/JS mismatch.
 * 3. Masks Function.prototype.toString() so patched APIs report "[native code]".
 * 4. Blocks WebRTC IP leaks, normalizes storage/network/screen signals, and farbles
 *    Canvas, OffscreenCanvas, WebGL, Audio, DOMRects, and high-res timers per session.
 * 5. Blocks major cross-site analytics, session-replay, adtech, and fingerprinting hosts.
 */
object PrivacyShield {

    private const val FALLBACK_CHROME_MAJOR = "159"
    private val secureRandom = SecureRandom()

    data class RuntimeProfile(
        val majorVersion: String,
        val fullVersion: String,
        val isMobile: Boolean,
        val userAgent: String,
        val primaryLanguage: String,
        val shortLanguage: String
    )

    private val BLOCKED_TRACKER_DOMAINS: Set<String> = setOf(
        // Google / Meta / Microsoft / Social analytics & ads
        "google-analytics.com",
        "googletagmanager.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "adservice.google.com",
        "pagead2.googlesyndication.com",
        "connect.facebook.net",
        "facebook.com",
        "facebook.net",
        "clarity.ms",
        "bat.bing.com",
        "analytics.tiktok.com",
        "sc-static.net",
        "tr.snapchat.com",
        "snap.licdn.com",
        "px.ads.linkedin.com",
        "ads-twitter.com",
        "static.ads-twitter.com",
        "ct.pinterest.com",
        "s.yimg.com",
        // Commercial fingerprinting & device-ID vendors
        "fpjs.io",
        "fingerprint.com",
        "fpcdn.io",
        "openfpcdn.io",
        "iovation.com",
        "threatmetrix.com",
        "h.online-metrix.net",
        "siftscience.com",
        "sift.com",
        "forter.com",
        "seon.io",
        // Product analytics & session replay
        "hotjar.com",
        "hotjar.io",
        "fullstory.com",
        "logrocket.com",
        "lr-ingest.io",
        "mouseflow.com",
        "smartlook.com",
        "crazyegg.com",
        "luckyorange.com",
        "mixpanel.com",
        "segment.io",
        "segment.com",
        "amplitude.com",
        "heapanalytics.com",
        "posthog.com",
        "rudderlabs.com",
        "rudderstack.com",
        "snowplowanalytics.com",
        "kissmetrics.com",
        "pendo.io",
        "intercom.io",
        "branch.io",
        "appsflyer.com",
        "adjust.com",
        "clevertap.com",
        "moengage.com",
        "webengage.com",
        "onesignal.com",
        // Telemetry & ad networks
        "newrelic.com",
        "nr-data.net",
        "browser-intake-datadoghq.com",
        "scorecardresearch.com",
        "quantserve.com",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "criteo.net",
        "adsrvr.org",
        "adnxs.com",
        "pubmatic.com",
        "rubiconproject.com",
        "openx.net",
        "casalemedia.com",
        "amazon-adsystem.com",
        "mc.yandex.ru",
        "static.cloudflareinsights.com"
    )

    private val TRACKING_QUERY_PARAMS: Set<String> = setOf(
        "utm_source",
        "utm_medium",
        "utm_campaign",
        "utm_term",
        "utm_content",
        "utm_id",
        "fbclid",
        "gclid",
        "dclid",
        "msclkid",
        "mc_cid",
        "mc_eid",
        "igshid"
    )

    fun generateSessionSeed(): Int = secureRandom.nextInt(Int.MAX_VALUE - 1) + 1

    fun buildRuntimeProfile(context: Context): RuntimeProfile {
        val major = extractMajorChromeVersion(context)
        val full = "$major.0.0.0"
        val isMobile = context.resources.configuration.smallestScreenWidthDp < 600
        val mobileToken = if (isMobile) " Mobile" else ""
        val ua =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) " +
                "Chrome/$full$mobileToken Safari/537.36"

        val locale = Locale.getDefault()
        val primaryLang = locale.toLanguageTag().takeIf { it.isNotBlank() && it != "und" } ?: "en-US"
        val shortLang = locale.language.takeIf { it.isNotBlank() } ?: "en"

        return RuntimeProfile(
            majorVersion = major,
            fullVersion = full,
            isMobile = isMobile,
            userAgent = ua,
            primaryLanguage = primaryLang,
            shortLanguage = shortLang
        )
    }

    /**
     * Applies both the reduced User-Agent string and matching HTTP Client Hints (Sec-CH-UA*)
     * so server-side header inspection matches client-side JavaScript values.
     */
    fun applyUserAgentAndClientHints(settings: WebSettings, profile: RuntimeProfile) {
        settings.userAgentString = profile.userAgent

        if (WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)) {
            try {
                val brands = listOf(
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Chromium")
                        .setMajorVersion(profile.majorVersion)
                        .setFullVersion(profile.fullVersion)
                        .build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Google Chrome")
                        .setMajorVersion(profile.majorVersion)
                        .setFullVersion(profile.fullVersion)
                        .build(),
                    UserAgentMetadata.BrandVersion.Builder()
                        .setBrand("Not_A Brand")
                        .setMajorVersion("24")
                        .setFullVersion("24.0.0.0")
                        .build()
                )

                val metadata = UserAgentMetadata.Builder()
                    .setBrandVersionList(brands)
                    .setFullVersion(profile.fullVersion)
                    .setPlatform("Android")
                    .setPlatformVersion("10.0.0")
                    .setArchitecture("")
                    .setModel("")
                    .setMobile(profile.isMobile)
                    .setBitness(UserAgentMetadata.BITNESS_DEFAULT)
                    .build()

                WebSettingsCompat.setUserAgentMetadata(settings, metadata)
            } catch (_: Throwable) {
            }
        }
    }

    private fun extractMajorChromeVersion(context: Context): String {
        return try {
            val versionName = WebViewCompat.getCurrentWebViewPackage(context)?.versionName
            val major = versionName?.substringBefore('.')?.toIntOrNull()
            if (major != null && major >= 100) major.toString() else FALLBACK_CHROME_MAJOR
        } catch (_: Throwable) {
            FALLBACK_CHROME_MAJOR
        }
    }

    fun isTrackerHost(host: String?, allowedRootDomain: String): Boolean {
        if (host.isNullOrBlank()) return false
        val normalized = host.lowercase(Locale.US)
        if (normalized == allowedRootDomain || normalized.endsWith(".$allowedRootDomain")) {
            return false
        }
        return BLOCKED_TRACKER_DOMAINS.any { tracker ->
            normalized == tracker || normalized.endsWith(".$tracker")
        }
    }

    /**
     * Strips common cross-site ad/campaign tracking parameters from a URL.
     * Returns null if no tracking parameters were present.
     */
    fun stripTrackingParamsIfNeeded(rawUrl: String): String? {
        return try {
            val uri = android.net.Uri.parse(rawUrl)
            val names = uri.queryParameterNames
            if (names.isEmpty() || names.none { it.lowercase(Locale.US) in TRACKING_QUERY_PARAMS }) {
                return null
            }
            val builder = uri.buildUpon().clearQuery()
            for (name in names) {
                if (name.lowercase(Locale.US) !in TRACKING_QUERY_PARAMS) {
                    uri.getQueryParameters(name).forEach { value ->
                        builder.appendQueryParameter(name, value)
                    }
                }
            }
            builder.build().toString()
        } catch (_: Throwable) {
            null
        }
    }

    fun buildDocumentStartScript(sessionSeed: Int, profile: RuntimeProfile): String {
        val majorJs = JSONObject.quote(profile.majorVersion)
        val fullJs = JSONObject.quote(profile.fullVersion)
        val mobileJs = if (profile.isMobile) "true" else "false"
        val primaryLangJs = JSONObject.quote(profile.primaryLanguage)
        val shortLangJs = JSONObject.quote(profile.shortLanguage)

        return """
            (function() {
              'use strict';
              if (window.__focusLockShieldInstalled) return;
              window.__focusLockShieldInstalled = true;

              try { window.name = ''; } catch (_) {}

              // 0. Native Function.prototype.toString() masking so overrides look native
              const nativeFnToString = Function.prototype.toString;
              const maskedFunctions = new WeakMap();
              function maskNative(fn, label) {
                if (typeof fn === 'function') {
                  maskedFunctions.set(fn, 'function ' + (label || fn.name || '') + '() { [native code] }');
                }
                return fn;
              }
              try {
                const patchedToString = function toString() {
                  if (maskedFunctions.has(this)) {
                    return maskedFunctions.get(this);
                  }
                  return nativeFnToString.call(this);
                };
                maskNative(patchedToString, 'toString');
                Object.defineProperty(Function.prototype, 'toString', {
                  value: patchedToString,
                  writable: true,
                  configurable: true
                });
              } catch (_) {}

              function defineGetter(obj, prop, getter) {
                try {
                  maskNative(getter, 'get ' + prop);
                  Object.defineProperty(obj, prop, {
                    get: getter,
                    configurable: true
                  });
                } catch (_) {}
              }

              // Deterministic Mulberry32 PRNG seeded per Reset session
              function createPrng(seed) {
                let state = seed >>> 0;
                return function() {
                  state = (state + 0x6D2B79F5) >>> 0;
                  let t = Math.imul(state ^ (state >>> 15), 1 | state);
                  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
                  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
                };
              }

              const SESSION_SEED = $sessionSeed;
              const CHROME_MAJOR = $majorJs;
              const CHROME_FULL = $fullJs;
              const IS_MOBILE = $mobileJs;
              const PRIMARY_LANG = $primaryLangJs;
              const SHORT_LANG = $shortLangJs;

              // 1. Block WebRTC to prevent STUN/ICE local & public IP leaks
              ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection', 'RTCDataChannel'].forEach(function(api) {
                try {
                  if (api in window) {
                    Object.defineProperty(window, api, {
                      value: undefined,
                      writable: false,
                      configurable: false
                    });
                  }
                } catch (_) {}
              });

              // 2. Normalize Navigator, Client Hints, Connection & Storage APIs
              try {
                const navProto = Object.getPrototypeOf(navigator);
                const langList = PRIMARY_LANG === SHORT_LANG
                  ? Object.freeze([PRIMARY_LANG])
                  : Object.freeze([PRIMARY_LANG, SHORT_LANG]);

                defineGetter(navProto, 'hardwareConcurrency', function() { return 8; });
                defineGetter(navProto, 'deviceMemory', function() { return 4; });
                defineGetter(navProto, 'platform', function() { return 'Linux armv8l'; });
                defineGetter(navProto, 'maxTouchPoints', function() { return 5; });
                defineGetter(navProto, 'language', function() { return PRIMARY_LANG; });
                defineGetter(navProto, 'languages', function() { return langList; });
                defineGetter(navProto, 'doNotTrack', function() { return null; });
                defineGetter(navProto, 'webdriver', function() { return false; });
                defineGetter(navProto, 'vendor', function() { return 'Google Inc.'; });

                const standardBrands = Object.freeze([
                  Object.freeze({ brand: 'Chromium', version: CHROME_MAJOR }),
                  Object.freeze({ brand: 'Google Chrome', version: CHROME_MAJOR }),
                  Object.freeze({ brand: 'Not_A Brand', version: '24' })
                ]);
                const fullBrandList = Object.freeze([
                  Object.freeze({ brand: 'Chromium', version: CHROME_FULL }),
                  Object.freeze({ brand: 'Google Chrome', version: CHROME_FULL }),
                  Object.freeze({ brand: 'Not_A Brand', version: '24.0.0.0' })
                ]);
                const uaToJson = maskNative(function toJSON() {
                  return { brands: standardBrands, mobile: IS_MOBILE, platform: 'Android' };
                }, 'toJSON');
                const uaHighEntropy = maskNative(function getHighEntropyValues() {
                  return Promise.resolve({
                    brands: standardBrands,
                    mobile: IS_MOBILE,
                    platform: 'Android',
                    platformVersion: '10.0.0',
                    architecture: '',
                    bitness: '',
                    model: '',
                    uaFullVersion: CHROME_FULL,
                    fullVersionList: fullBrandList
                  });
                }, 'getHighEntropyValues');

                const standardUAData = {
                  brands: standardBrands,
                  mobile: IS_MOBILE,
                  platform: 'Android',
                  toJSON: uaToJson,
                  getHighEntropyValues: uaHighEntropy
                };
                defineGetter(navProto, 'userAgentData', function() { return standardUAData; });

                // Normalize Network Information API (hides exact RTT/downlink/connection type)
                if ('connection' in navigator) {
                  const fakeConn = {
                    effectiveType: '4g',
                    rtt: 50,
                    downlink: 10,
                    saveData: false,
                    onchange: null,
                    addEventListener: maskNative(function addEventListener() {}, 'addEventListener'),
                    removeEventListener: maskNative(function removeEventListener() {}, 'removeEventListener')
                  };
                  defineGetter(navProto, 'connection', function() { return fakeConn; });
                }

                // Clamp StorageManager.estimate() to prevent disk-size fingerprinting
                if (navigator.storage && typeof navigator.storage.estimate === 'function') {
                  const origEstimate = navigator.storage.estimate.bind(navigator.storage);
                  const wrappedEstimate = maskNative(function estimate() {
                    return origEstimate().then(function(res) {
                      return {
                        usage: (res && typeof res.usage === 'number') ? res.usage : 0,
                        quota: 2147483648
                      };
                    }).catch(function() {
                      return { usage: 0, quota: 2147483648 };
                    });
                  }, 'estimate');
                  navigator.storage.estimate = wrappedEstimate;
                }

                // Disable Battery API & hide media device hardware IDs
                try {
                  Object.defineProperty(navProto, 'getBattery', { value: undefined, configurable: true });
                } catch (_) {}
                if (navigator.mediaDevices && typeof navigator.mediaDevices.enumerateDevices === 'function') {
                  navigator.mediaDevices.enumerateDevices = maskNative(function enumerateDevices() {
                    return Promise.resolve([]);
                  }, 'enumerateDevices');
                }
              } catch (_) {}

              // 3. Clamp Screen dimensions to current viewport (hides hardware size in split/floating window)
              try {
                const screenProto = Object.getPrototypeOf(screen);
                const origW = screen.width;
                const origH = screen.height;
                defineGetter(screenProto, 'width', function() { return window.innerWidth > 0 ? window.innerWidth : origW; });
                defineGetter(screenProto, 'height', function() { return window.innerHeight > 0 ? window.innerHeight : origH; });
                defineGetter(screenProto, 'availWidth', function() { return window.innerWidth > 0 ? window.innerWidth : origW; });
                defineGetter(screenProto, 'availHeight', function() { return window.innerHeight > 0 ? window.innerHeight : origH; });
                defineGetter(screenProto, 'colorDepth', function() { return 24; });
                defineGetter(screenProto, 'pixelDepth', function() { return 24; });
              } catch (_) {}

              // 4. Canvas 2D & OffscreenCanvas readback farbling
              try {
                function applyFarbleToImageData(imageData) {
                  const data = imageData && imageData.data;
                  if (!data || data.length < 4) return;
                  const rand = createPrng(SESSION_SEED ^ (imageData.width * 31 + imageData.height));
                  const pixelCount = data.length >>> 2;
                  const step = Math.max(1, Math.floor(pixelCount / 64));
                  for (let p = 0; p < pixelCount; p += step) {
                    const idx = p << 2;
                    if (data[idx + 3] === 0) continue;
                    const delta = rand() > 0.5 ? 1 : -1;
                    const channel = Math.floor(rand() * 3);
                    const val = data[idx + channel];
                    data[idx + channel] = val === 0 ? 1 : (val === 255 ? 254 : val + delta);
                  }
                }

                function createFarbledClone(sourceCanvas) {
                  const w = sourceCanvas.width;
                  const h = sourceCanvas.height;
                  if (!w || !h) return sourceCanvas;
                  const clone = document.createElement('canvas');
                  clone.width = w;
                  clone.height = h;
                  const ctx = clone.getContext('2d');
                  if (!ctx) return sourceCanvas;
                  ctx.drawImage(sourceCanvas, 0, 0);
                  const img = ctx.getImageData(0, 0, w, h);
                  applyFarbleToImageData(img);
                  ctx.putImageData(img, 0, 0);
                  return clone;
                }

                const origGetImageData = CanvasRenderingContext2D.prototype.getImageData;
                CanvasRenderingContext2D.prototype.getImageData = maskNative(function getImageData() {
                  const result = origGetImageData.apply(this, arguments);
                  try { applyFarbleToImageData(result); } catch (_) {}
                  return result;
                }, 'getImageData');

                const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
                HTMLCanvasElement.prototype.toDataURL = maskNative(function toDataURL() {
                  try {
                    const clone = createFarbledClone(this);
                    return origToDataURL.apply(clone, arguments);
                  } catch (_) {
                    return origToDataURL.apply(this, arguments);
                  }
                }, 'toDataURL');

                const origToBlob = HTMLCanvasElement.prototype.toBlob;
                HTMLCanvasElement.prototype.toBlob = maskNative(function toBlob() {
                  try {
                    const clone = createFarbledClone(this);
                    return origToBlob.apply(clone, arguments);
                  } catch (_) {
                    return origToBlob.apply(this, arguments);
                  }
                }, 'toBlob');

                if (typeof OffscreenCanvas !== 'undefined' && OffscreenCanvas.prototype.convertToBlob) {
                  const origConvertToBlob = OffscreenCanvas.prototype.convertToBlob;
                  OffscreenCanvas.prototype.convertToBlob = maskNative(function convertToBlob() {
                    try {
                      const ctx = this.getContext('2d');
                      if (ctx && this.width && this.height) {
                        const img = ctx.getImageData(0, 0, this.width, this.height);
                        applyFarbleToImageData(img);
                        ctx.putImageData(img, 0, 0);
                      }
                    } catch (_) {}
                    return origConvertToBlob.apply(this, arguments);
                  }, 'convertToBlob');
                }
              } catch (_) {}

              // 5. WebGL & WebGL2 GPU Vendor / Renderer normalization
              try {
                function patchWebGL(proto) {
                  if (!proto || typeof proto.getParameter !== 'function') return;
                  const origGetParam = proto.getParameter;
                  proto.getParameter = maskNative(function getParameter(param) {
                    if (param === 37445) return 'Google Inc. (Qualcomm)';
                    if (param === 37446) return 'ANGLE (Qualcomm, Adreno (TM) 610, OpenGL ES 3.2)';
                    if (param === 7936) return 'WebKit';
                    if (param === 7937) return 'WebKit WebGL';
                    return origGetParam.apply(this, arguments);
                  }, 'getParameter');
                }
                if (typeof WebGLRenderingContext !== 'undefined') patchWebGL(WebGLRenderingContext.prototype);
                if (typeof WebGL2RenderingContext !== 'undefined') patchWebGL(WebGL2RenderingContext.prototype);
              } catch (_) {}

              // 6. AudioBuffer & AnalyserNode per-session farbling
              try {
                if (typeof AudioBuffer !== 'undefined' && AudioBuffer.prototype.getChannelData) {
                  const patchedBuffers = new WeakSet();
                  const origGetChannelData = AudioBuffer.prototype.getChannelData;
                  AudioBuffer.prototype.getChannelData = maskNative(function getChannelData(channel) {
                    const data = origGetChannelData.apply(this, arguments);
                    try {
                      if (data && data.length > 0 && !patchedBuffers.has(data)) {
                        patchedBuffers.add(data);
                        const rand = createPrng(SESSION_SEED ^ (channel + 17));
                        const step = Math.max(1, Math.floor(data.length / 128));
                        for (let i = 0; i < data.length; i += step) {
                          data[i] = data[i] + (rand() - 0.5) * 1e-7;
                        }
                      }
                    } catch (_) {}
                    return data;
                  }, 'getChannelData');
                }

                if (typeof AnalyserNode !== 'undefined' && AnalyserNode.prototype.getFloatFrequencyData) {
                  const origFreq = AnalyserNode.prototype.getFloatFrequencyData;
                  AnalyserNode.prototype.getFloatFrequencyData = maskNative(function getFloatFrequencyData(arr) {
                    const res = origFreq.apply(this, arguments);
                    try {
                      if (arr && arr.length > 0) {
                        const rand = createPrng(SESSION_SEED ^ 991);
                        const step = Math.max(1, Math.floor(arr.length / 32));
                        for (let i = 0; i < arr.length; i += step) {
                          if (Number.isFinite(arr[i])) arr[i] += (rand() - 0.5) * 1e-4;
                        }
                      }
                    } catch (_) {}
                    return res;
                  }, 'getFloatFrequencyData');
                }
              } catch (_) {}

              // 7. Sub-pixel DOMRect farbling (disrupts font/layout fingerprinting safely)
              try {
                const rectRand = createPrng(SESSION_SEED ^ 4099);
                const rectNoiseX = (rectRand() - 0.5) * 1e-4;
                const rectNoiseY = (rectRand() - 0.5) * 1e-4;

                const origGetBCR = Element.prototype.getBoundingClientRect;
                Element.prototype.getBoundingClientRect = maskNative(function getBoundingClientRect() {
                  const r = origGetBCR.apply(this, arguments);
                  if (typeof DOMRect === 'function' && r && (r.width > 0 || r.height > 0)) {
                    return new DOMRect(r.x, r.y, r.width + rectNoiseX, r.height + rectNoiseY);
                  }
                  return r;
                }, 'getBoundingClientRect');
              } catch (_) {}

              // 8. Coarsen performance.now() to 0.1ms to blunt hardware timing fingerprints
              try {
                if (typeof Performance !== 'undefined' && Performance.prototype.now) {
                  const origNow = Performance.prototype.now;
                  Performance.prototype.now = maskNative(function now() {
                    return Math.floor(origNow.call(this) * 10) / 10;
                  }, 'now');
                }
              } catch (_) {}
            })();
        """.trimIndent()
    }
}
