package com.focuslock.browser

import java.security.SecureRandom
import java.util.Locale

/**
 * Privacy & Anti-Fingerprinting Engine.
 *
 * 1. Supplies a reduced, high-population mobile Chrome User-Agent so the app blends
 *    into millions of standard Android devices instead of exposing phone model or OS version.
 * 2. Blocks common cross-site analytics and fingerprinting domains on sub-resource requests.
 * 3. Generates a Document-Start JavaScript shield seeded with a fresh per-session random seed
 *    so Canvas, WebGL, Audio, and Navigator fingerprints look standard and change completely
 *    every time the user taps Reset.
 */
object PrivacyShield {

    /**
     * Chrome's official Reduced User-Agent string for Android devices.
     * Hides exact device model and Android build number.
     */
    const val STANDARD_USER_AGENT: String =
        "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    private val secureRandom = SecureRandom()

    /**
     * Known cross-site trackers, analytics, and commercial fingerprinting scripts
     * that can link sessions across resets.
     */
    private val BLOCKED_TRACKER_DOMAINS: Set<String> = setOf(
        "google-analytics.com",
        "googletagmanager.com",
        "doubleclick.net",
        "googlesyndication.com",
        "googleadservices.com",
        "connect.facebook.net",
        "facebook.com",
        "clarity.ms",
        "hotjar.com",
        "mixpanel.com",
        "segment.io",
        "segment.com",
        "amplitude.com",
        "fpjs.io",
        "fingerprint.com",
        "openfpcdn.io",
        "newrelic.com",
        "nr-data.net",
        "scorecardresearch.com",
        "quantserve.com",
        "taboola.com",
        "outbrain.com",
        "criteo.com",
        "adsrvr.org"
    )

    /**
     * Generates a fresh 31-bit random seed used for deterministic per-session farbling.
     * Called on app start and every time the user triggers Reset.
     */
    fun generateSessionSeed(): Int = secureRandom.nextInt(Int.MAX_VALUE - 1) + 1

    /**
     * Returns true if the given sub-resource host is a known cross-site tracker,
     * while guaranteeing we never accidentally block the user's allowed target domain.
     */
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
     * Builds the JavaScript shield injected BEFORE any website script executes.
     */
    fun buildDocumentStartScript(sessionSeed: Int): String {
        return """
            (function() {
              'use strict';
              if (window.__focusLockShieldInstalled) return;
              window.__focusLockShieldInstalled = true;

              // Clear cross-navigation window.name carrier
              try { window.name = ''; } catch (_) {}

              // Deterministic Mulberry32 PRNG seeded per Reset session (Brave-style farbling)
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

              function defineGetter(obj, prop, getter) {
                try {
                  Object.defineProperty(obj, prop, {
                    get: getter,
                    configurable: true
                  });
                } catch (_) {}
              }

              // 1. Normalize high-entropy navigator properties to a common Android Chrome profile
              try {
                const navProto = Object.getPrototypeOf(navigator);
                defineGetter(navProto, 'hardwareConcurrency', () => 8);
                defineGetter(navProto, 'deviceMemory', () => 4);
                defineGetter(navProto, 'platform', () => 'Linux armv8l');
                defineGetter(navProto, 'maxTouchPoints', () => 5);
                defineGetter(navProto, 'language', () => 'en-US');
                defineGetter(navProto, 'languages', () => Object.freeze(['en-US', 'en']));
                defineGetter(navProto, 'doNotTrack', () => null);
                defineGetter(navProto, 'webdriver', () => false);
                defineGetter(navProto, 'vendor', () => 'Google Inc.');

                // Mask Client Hints (navigator.userAgentData)
                const standardBrands = Object.freeze([
                  Object.freeze({ brand: 'Chromium', version: '131' }),
                  Object.freeze({ brand: 'Google Chrome', version: '131' }),
                  Object.freeze({ brand: 'Not_A Brand', version: '24' })
                ]);
                const standardUAData = {
                  brands: standardBrands,
                  mobile: true,
                  platform: 'Android',
                  toJSON: function() {
                    return { brands: standardBrands, mobile: true, platform: 'Android' };
                  },
                  getHighEntropyValues: function(hints) {
                    return Promise.resolve({
                      brands: standardBrands,
                      mobile: true,
                      platform: 'Android',
                      platformVersion: '10.0.0',
                      architecture: '',
                      bitness: '',
                      model: '',
                      uaFullVersion: '131.0.0.0',
                      fullVersionList: standardBrands
                    });
                  }
                };
                defineGetter(navProto, 'userAgentData', () => standardUAData);

                // Remove Battery Status API (classic hardware fingerprinting vector)
                try {
                  Object.defineProperty(navProto, 'getBattery', {
                    value: undefined,
                    configurable: true
                  });
                } catch (_) {}

                // Hide hardware media device IDs
                if (navigator.mediaDevices && typeof navigator.mediaDevices.enumerateDevices === 'function') {
                  navigator.mediaDevices.enumerateDevices = function() {
                    return Promise.resolve([]);
                  };
                }
              } catch (_) {}

              // 2. Canvas 2D readback farbling (leaves visible canvas untouched, alters fingerprint readouts)
              try {
                function applyFarbleToImageData(imageData) {
                  const data = imageData && imageData.data;
                  if (!data || data.length < 4) return;
                  const rand = createPrng(SESSION_SEED ^ (imageData.width * 31 + imageData.height));
                  const pixelCount = data.length >>> 2;
                  const step = Math.max(1, Math.floor(pixelCount / 64));
                  for (let p = 0; p < pixelCount; p += step) {
                    const idx = p << 2;
                    if (data[idx + 3] === 0) continue; // preserve transparent pixels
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
                CanvasRenderingContext2D.prototype.getImageData = function(sx, sy, sw, sh) {
                  const result = origGetImageData.apply(this, arguments);
                  try { applyFarbleToImageData(result); } catch (_) {}
                  return result;
                };

                const origToDataURL = HTMLCanvasElement.prototype.toDataURL;
                HTMLCanvasElement.prototype.toDataURL = function() {
                  try {
                    const clone = createFarbledClone(this);
                    return origToDataURL.apply(clone, arguments);
                  } catch (_) {
                    return origToDataURL.apply(this, arguments);
                  }
                };

                const origToBlob = HTMLCanvasElement.prototype.toBlob;
                HTMLCanvasElement.prototype.toBlob = function() {
                  try {
                    const clone = createFarbledClone(this);
                    return origToBlob.apply(clone, arguments);
                  } catch (_) {
                    return origToBlob.apply(this, arguments);
                  }
                };
              } catch (_) {}

              // 3. WebGL GPU Vendor / Renderer normalization
              try {
                function patchWebGL(proto) {
                  if (!proto || typeof proto.getParameter !== 'function') return;
                  const origGetParam = proto.getParameter;
                  proto.getParameter = function(param) {
                    if (param === 37445) return 'Google Inc. (Qualcomm)';
                    if (param === 37446) return 'ANGLE (Qualcomm, Adreno (TM) 610, OpenGL ES 3.2)';
                    if (param === 7936) return 'WebKit';
                    if (param === 7937) return 'WebKit WebGL';
                    return origGetParam.apply(this, arguments);
                  };
                }
                if (typeof WebGLRenderingContext !== 'undefined') {
                  patchWebGL(WebGLRenderingContext.prototype);
                }
                if (typeof WebGL2RenderingContext !== 'undefined') {
                  patchWebGL(WebGL2RenderingContext.prototype);
                }
              } catch (_) {}

              // 4. AudioContext fingerprint noise (imperceptible 1e-7 farbling per session)
              try {
                if (typeof AudioBuffer !== 'undefined' && AudioBuffer.prototype.getChannelData) {
                  const patchedBuffers = new WeakSet();
                  const origGetChannelData = AudioBuffer.prototype.getChannelData;
                  AudioBuffer.prototype.getChannelData = function(channel) {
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
                  };
                }
              } catch (_) {}
            })();
        """.trimIndent()
    }
}
